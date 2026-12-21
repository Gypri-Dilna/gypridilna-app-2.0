import React, { useEffect, useState, useRef, useCallback } from 'react';
import { Html5Qrcode, Html5QrcodeSupportedFormats } from 'html5-qrcode';
import { triggerHaptic } from '../mobile';
import { CameraIcon, QrCodeIcon, SuccessIcon, WarningIcon, DesktopIcon, ExternalLinkIcon } from './icons';
import { InventoryItem } from '../types';

interface MobileRemoteScannerProps {
    onLookupItem: (qrPayload: string) => Promise<InventoryItem | null>;
    onSelectItem?: (item: InventoryItem) => void;
    onClose?: () => void;
}

const READER_ID = 'remote-mobile-reader';

export const MobileRemoteScanner: React.FC<MobileRemoteScannerProps> = ({ onLookupItem, onSelectItem, onClose }) => {
    const [scanMode, setScanMode] = useState<'local' | 'pc'>('local');
    const [pairedSessionId, setPairedSessionId] = useState<string | null>(() => {
        return localStorage.getItem('gypri_paired_pc_session') || null;
    });
    const [isScanning, setIsScanning] = useState<boolean>(false);
    const [errorMsg, setErrorMsg] = useState<string | null>(null);
    const [scannedItem, setScannedItem] = useState<InventoryItem | null>(null);
    const [scannedFeedback, setScannedFeedback] = useState<{ title: string; location_code: string; mode: 'pc' | 'local' | 'error'; item?: InventoryItem } | null>(null);

    const scanModeRef = useRef(scanMode);
    useEffect(() => { scanModeRef.current = scanMode; }, [scanMode]);

    const pairedSessionIdRef = useRef(pairedSessionId);
    useEffect(() => { pairedSessionIdRef.current = pairedSessionId; }, [pairedSessionId]);

    const scannerRef = useRef<Html5Qrcode | null>(null);
    const isProcessingRef = useRef<boolean>(false);
    const lastScannedQrRef = useRef<string>('');
    const lastScannedTimeRef = useRef<number>(0);

    // Heartbeat Ping & Auto-Disconnect Lifecycle
    useEffect(() => {
        if (scanMode !== 'pc' || !pairedSessionId) return;

        const deviceName = /iPhone|iPad|iPod/i.test(navigator.userAgent)
            ? 'iPhone'
            : /Android/i.test(navigator.userAgent)
            ? 'Android'
            : 'Mobilní skener';

        const sendPing = async () => {
            try {
                await fetch('/api/inventory/remote-scan/ping', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({
                        session_id: pairedSessionId,
                        device_name: deviceName
                    })
                });
            } catch (e) {}
        };

        sendPing();
        const pingInterval = setInterval(sendPing, 2000);

        const handleUnload = () => {
            if (pairedSessionIdRef.current) {
                const blob = new Blob([JSON.stringify({ session_id: pairedSessionIdRef.current })], { type: 'application/json' });
                if (navigator.sendBeacon) {
                    navigator.sendBeacon('/api/inventory/remote-scan/disconnect', blob);
                } else {
                    fetch('/api/inventory/remote-scan/disconnect', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ session_id: pairedSessionIdRef.current }),
                        keepalive: true
                    }).catch(() => {});
                }
            }
        };

        window.addEventListener('beforeunload', handleUnload);
        window.addEventListener('pagehide', handleUnload);

        return () => {
            clearInterval(pingInterval);
            window.removeEventListener('beforeunload', handleUnload);
            window.removeEventListener('pagehide', handleUnload);
            handleUnload();
        };
    }, [scanMode, pairedSessionId]);

    // Camera lifecycle
    // - Opens the camera ONCE: no permission probe and no getCameras() call, both of which
    //   opened and closed the camera hardware again (each open costs ~0.5-1.5 s on Android).
    // - Lets the browser pick the main rear camera via facingMode instead of forcing the last
    //   device in the list (often an ultra-wide/tele/depth lens that cannot focus on a label).
    // - Uses the phone's native QR detector when available and decodes QR codes only.
    // - Never leaves a camera running after unmount / restart (stuck "camera in use").
    type CameraState = 'starting' | 'granted' | 'denied' | 'insecure' | 'not_found' | 'busy' | 'error';
    const [cameraState, setCameraState] = useState<CameraState>('starting');
    const [videoDevices, setVideoDevices] = useState<MediaDeviceInfo[]>([]);
    const isNativeApp = typeof (window as any).AndroidGoogleAuth !== 'undefined';
    const canOpenAppSettings = isNativeApp && typeof (window as any).AndroidGoogleAuth?.openAppSettings === 'function';

    const startTokenRef = useRef<number>(0);
    const pendingStartRef = useRef<Promise<unknown> | null>(null);
    const currentDeviceIdRef = useRef<string | undefined>(undefined);

    const onLookupItemRef = useRef(onLookupItem);
    onLookupItemRef.current = onLookupItem;

    const classifyCameraError = (err: any): CameraState => {
        const text = `${err?.name || ''} ${err?.message || ''} ${typeof err === 'string' ? err : ''}`.toLowerCase();
        if (/notallowed|permission|denied|securityerror/.test(text)) return 'denied';
        if (/notfound|devicesnotfound|requested device not found|no camera/.test(text)) return 'not_found';
        if (/notreadable|could not start|trackstart|in use|aborterror/.test(text)) return 'busy';
        return 'error';
    };

    const stopScanner = useCallback(async () => {
        const scanner = scannerRef.current;
        scannerRef.current = null;
        if (!scanner) return;
        // If a start() is still in flight, wait for it so we can stop the stream it opens.
        if (pendingStartRef.current) {
            try { await pendingStartRef.current; } catch (e) {}
        }
        try { if (scanner.isScanning) await scanner.stop(); } catch (e) {}
        try { scanner.clear(); } catch (e) {}
    }, []);

    const applyHardwareZoomAndFocus = (scanner: Html5Qrcode) => {
        try {
            const capabilities = scanner.getRunningTrackCapabilities() as any;
            const advanced: any[] = [];
            if (capabilities?.focusMode?.includes?.('continuous')) advanced.push({ focusMode: 'continuous' });
            if (capabilities?.exposureMode?.includes?.('continuous')) advanced.push({ exposureMode: 'continuous' });
            if (capabilities?.zoom) {
                const min = capabilities.zoom.min || 1;
                const max = capabilities.zoom.max || 4;
                advanced.push({ zoom: Math.min(max, Math.max(min, 2.0)) });
            }
            if (advanced.length > 0) {
                scanner.applyVideoConstraints({ advanced } as any).catch(() => {});
            }
        } catch (e) {
            // Capabilities API not supported (e.g. iOS Safari) - fine, defaults are used.
        }
    };

    const refreshVideoDevices = async () => {
        try {
            const all = await navigator.mediaDevices.enumerateDevices();
            setVideoDevices(all.filter(d => d.kind === 'videoinput'));
        } catch (e) {}
    };

    const handleDecoded = async (decodedText: string) => {
        const lastScannedKey = `${decodedText}_${scanModeRef.current}`;
        if (lastScannedQrRef.current === lastScannedKey && (Date.now() - lastScannedTimeRef.current < 5000)) {
            return;
        }
        if (isProcessingRef.current) return;
        isProcessingRef.current = true;
        lastScannedQrRef.current = lastScannedKey;
        lastScannedTimeRef.current = Date.now();

        if (decodedText.startsWith('PAIR:')) {
            const sessionId = decodedText.replace('PAIR:', '').trim();
            setPairedSessionId(sessionId);
            localStorage.setItem('gypri_paired_pc_session', sessionId);
            setScanMode('pc');
            triggerHaptic('success');
            setScannedFeedback({
                title: `Spárováno s PC (${sessionId})`,
                location_code: 'SPÁROVÁNO ÚSPĚŠNĚ',
                mode: 'pc'
            });
            setTimeout(() => { setScannedFeedback(null); isProcessingRef.current = false; }, 2200);
            return;
        }

        try {
            const item = await onLookupItemRef.current(decodedText);

            if (!item) {
                triggerHaptic('error');
                setScannedFeedback({
                    title: `Kód '${decodedText}' nebyl nalezen v databázi!`,
                    location_code: 'NEEXISTUJE',
                    mode: 'error'
                } as any);
                setTimeout(() => { setScannedFeedback(null); isProcessingRef.current = false; }, 3200);
                return;
            }

            triggerHaptic('success');

            if (scanModeRef.current === 'pc') {
                const targetSession = pairedSessionIdRef.current;
                if (!targetSession) {
                    setErrorMsg("Není spárováno PC. Naskenuj nejprve QR kód na obrazovce počítače.");
                    setTimeout(() => { setErrorMsg(null); isProcessingRef.current = false; }, 3000);
                    return;
                }

                const res = await fetch('/api/inventory/remote-scan', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ session_id: targetSession, qr_code: decodedText })
                });

                if (res.ok) {
                    setScannedFeedback({
                        title: item.title,
                        location_code: `${item.location_code || 'Bez lokace'} (Odesláno na PC)`,
                        mode: 'pc',
                        item
                    } as any);
                    setTimeout(() => { setScannedFeedback(null); isProcessingRef.current = false; }, 2800);
                } else {
                    setErrorMsg("Chyba při odesílání skenu na PC.");
                    setTimeout(() => { setErrorMsg(null); isProcessingRef.current = false; }, 2500);
                }
            } else {
                setScannedItem(item);
                setScannedFeedback({
                    title: item.title,
                    location_code: item.location_code || 'Bez lokace',
                    mode: 'local',
                    item
                } as any);
                setTimeout(() => { setScannedFeedback(null); isProcessingRef.current = false; }, 4500);
            }
        } catch (dbErr) {
            setErrorMsg("Chyba ověřování v databázi.");
            setTimeout(() => { setErrorMsg(null); isProcessingRef.current = false; }, 2500);
        }
    };
    const handleDecodedRef = useRef(handleDecoded);
    handleDecodedRef.current = handleDecoded;

    const startCamera = useCallback(async (deviceId?: string) => {
        const token = ++startTokenRef.current;
        const isCurrent = () => token === startTokenRef.current;

        setErrorMsg(null);
        setIsScanning(false);
        setCameraState('starting');
        isProcessingRef.current = false;

        const isLocalHost = ['localhost', '127.0.0.1'].includes(window.location.hostname);
        if (!window.isSecureContext && !isLocalHost) {
            setCameraState('insecure');
            return;
        }
        if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
            setCameraState('error');
            return;
        }

        await stopScanner();
        if (!isCurrent() || !document.getElementById(READER_ID)) return;

        const scanConfig = (videoConstraints: MediaTrackConstraints) => ({
            fps: 15,
            qrbox: (w: number, h: number) => {
                const size = Math.floor(Math.min(w, h) * 0.72);
                return { width: size, height: size };
            },
            // When videoConstraints is set, html5-qrcode uses it instead of the first argument.
            videoConstraints
        });

        const resolution = { width: { ideal: 1280 }, height: { ideal: 720 } };
        const attempts: MediaTrackConstraints[] = deviceId
            ? [{ ...resolution, deviceId: { exact: deviceId } }]
            : [
                { ...resolution, facingMode: { ideal: 'environment' } },
                { facingMode: 'environment' },
                {} // any camera at all (tablets / unusual devices)
            ];

        let lastError: any = null;
        for (const constraints of attempts) {
            const scanner = new Html5Qrcode(READER_ID, {
                verbose: false,
                formatsToSupport: [Html5QrcodeSupportedFormats.QR_CODE],
                useBarCodeDetectorIfSupported: true
            });
            scannerRef.current = scanner;
            const startPromise = scanner.start(
                constraints as any,
                scanConfig(constraints),
                (text) => { handleDecodedRef.current(text); },
                () => {}
            );
            pendingStartRef.current = startPromise;
            try {
                await startPromise;
                lastError = null;
            } catch (err) {
                lastError = err;
            } finally {
                if (pendingStartRef.current === startPromise) pendingStartRef.current = null;
            }

            if (!isCurrent()) {
                // Unmounted or restarted while the camera was opening: release it right away.
                if (scannerRef.current === scanner) await stopScanner();
                else { try { if (scanner.isScanning) await scanner.stop(); scanner.clear(); } catch (e) {} }
                return;
            }
            if (!lastError) {
                currentDeviceIdRef.current = (scanner.getRunningTrackSettings() as any)?.deviceId;
                setIsScanning(true);
                setCameraState('granted');
                applyHardwareZoomAndFocus(scanner);
                refreshVideoDevices();
                return;
            }

            console.warn('Camera start attempt failed:', constraints, lastError);
            try { scanner.clear(); } catch (e) {}
            scannerRef.current = null;
            const kind = classifyCameraError(lastError);
            if (kind === 'denied' || kind === 'not_found') break; // retrying with other constraints won't help
        }

        setCameraState(classifyCameraError(lastError));
    }, [stopScanner]);

    // Start on mount, release on unmount. Pause while the app/tab is in the background:
    // Android takes the camera away from hidden pages, which used to leave a frozen/black feed.
    useEffect(() => {
        startCamera();

        const handleVisibility = () => {
            if (document.visibilityState === 'hidden') {
                startTokenRef.current++;
                stopScanner();
                setIsScanning(false);
            } else {
                startCamera(currentDeviceIdRef.current);
            }
        };
        document.addEventListener('visibilitychange', handleVisibility);

        return () => {
            document.removeEventListener('visibilitychange', handleVisibility);
            startTokenRef.current++;
            stopScanner();
        };
    }, [startCamera, stopScanner]);

    const handleSwitchCamera = () => {
        if (videoDevices.length <= 1) return;
        const currentIndex = videoDevices.findIndex(d => d.deviceId === currentDeviceIdRef.current);
        const next = videoDevices[(currentIndex + 1) % videoDevices.length];
        if (next) startCamera(next.deviceId);
    };

    const handleUnpairPC = () => {
        setPairedSessionId(null);
        localStorage.removeItem('gypri_paired_pc_session');
    };

    return (
        <div className="space-y-4 font-sans max-w-md mx-auto animate-fadeIn">
            {/* Mode Switcher Banner: Local Scan (Default - Left) vs Scan to PC (Right) */}
            <div className="bg-brand-dark border border-brand-border p-2 rounded-2xl grid grid-cols-2 gap-2 shadow-xl">
                <button
                    type="button"
                    onClick={() => setScanMode('local')}
                    className={`py-2.5 px-3 rounded-xl text-xs font-bold transition flex items-center justify-center gap-1.5 ${
                        scanMode === 'local'
                            ? 'bg-brand-teal text-black shadow-lg shadow-brand-teal/20'
                            : 'text-gray-300 hover:bg-brand-darker hover:text-white'
                    }`}
                >
                    <CameraIcon className="h-4 w-4" />
                    <span>Skenovat lokálně</span>
                </button>

                <button
                    type="button"
                    onClick={() => setScanMode('pc')}
                    className={`py-2.5 px-3 rounded-xl text-xs font-bold transition flex items-center justify-center gap-1.5 ${
                        scanMode === 'pc'
                            ? 'bg-brand-teal text-black shadow-lg shadow-brand-teal/20'
                            : 'text-gray-300 hover:bg-brand-darker hover:text-white'
                    }`}
                >
                    <DesktopIcon className="h-4 w-4" />
                    <span>Skenovat do PC</span>
                </button>
            </div>

            {/* Viewport & Subheader Container (DOM persistent to keep camera stream alive without blackouts) */}
            <div className="space-y-4">
                <style>{`
                    @keyframes modeSwitchFade {
                        from {
                            opacity: 0.2;
                            transform: translateY(8px) scale(0.985);
                        }
                        to {
                            opacity: 1;
                            transform: translateY(0) scale(1);
                        }
                    }
                    .animate-mode-switch {
                        animation: modeSwitchFade 0.25s cubic-bezier(0.16, 1, 0.3, 1) forwards;
                    }
                `}</style>

                {/* PC Pairing Status Subheader */}
                {scanMode === 'pc' && (
                    <div key="pc-subheader" className="animate-mode-switch bg-brand-dark border border-brand-teal/30 p-3 rounded-xl space-y-2 text-xs">
                        <div className="flex items-center justify-between">
                            <div className="flex items-center gap-2">
                                <div className={`w-2.5 h-2.5 rounded-full ${pairedSessionId ? 'bg-emerald-400 animate-ping' : 'bg-amber-400'}`} />
                                <span className="font-mono text-gray-200 font-bold">
                                    {pairedSessionId ? `Spárováno s PC (${pairedSessionId})` : 'Nespárováno: Naskenuj QR na PC nebo zadej kód'}
                                </span>
                            </div>
                            {pairedSessionId && (
                                <button
                                    type="button"
                                    onClick={handleUnpairPC}
                                    className="px-2.5 py-1 text-[10px] text-rose-300 hover:text-white bg-rose-500/20 hover:bg-rose-500 border border-rose-500/40 rounded-lg font-bold transition"
                                >
                                    Odpojit
                                </button>
                            )}
                        </div>

                        {!pairedSessionId && (
                            <form
                                onSubmit={(e) => {
                                    e.preventDefault();
                                    const form = e.target as HTMLFormElement;
                                    const input = form.elements.namedItem('manualSession') as HTMLInputElement;
                                    const val = input.value.trim();
                                    if (val) {
                                        setPairedSessionId(val);
                                        localStorage.setItem('gypri_paired_pc_session', val);
                                        setScannedFeedback({
                                            title: `Spárováno s PC (${val})`,
                                            location_code: 'PAIRING SUCCESS',
                                            mode: 'pc'
                                        });
                                        setTimeout(() => setScannedFeedback(null), 2000);
                                    }
                                }}
                                className="flex gap-2 pt-1"
                            >
                                <input
                                    type="text"
                                    name="manualSession"
                                    placeholder="Zadej kód relace z PC (např. pc_a1b2c3)..."
                                    className="flex-1 px-3 py-1.5 bg-brand-darker border border-brand-border rounded-xl text-white text-xs font-mono focus:outline-none focus:border-brand-teal"
                                />
                                <button
                                    type="submit"
                                    className="px-3 py-1.5 bg-brand-teal hover:bg-brand-teal-hover text-black font-bold text-xs rounded-xl shadow transition"
                                >
                                    Spárovat
                                </button>
                            </form>
                        )}
                    </div>
                )}

                {/* Live Camera Scanner Viewport (Fixed Height 340px to prevent layout jump/stretch) */}
                <div className={`relative rounded-2xl overflow-hidden border-4 transition-all duration-300 bg-black h-[340px] max-h-[340px] w-full shadow-2xl flex items-center justify-center ${
                    scannedFeedback?.mode === 'error'
                        ? 'animate-edge-red'
                        : scannedFeedback?.mode === 'pc'
                        ? 'animate-edge-green'
                        : 'border-brand-teal/30'
                }`}>
                    <style>{`
                        @keyframes edgePulseRed {
                            0%, 100% {
                                border-color: rgba(244, 63, 94, 0.9);
                                box-shadow: 0 0 15px rgba(244, 63, 94, 0.6), inset 0 0 12px rgba(244, 63, 94, 0.4);
                            }
                            50% {
                                border-color: rgba(255, 255, 255, 1);
                                box-shadow: 0 0 40px rgba(244, 63, 94, 1), inset 0 0 25px rgba(244, 63, 94, 0.8);
                            }
                        }
                        @keyframes edgePulseGreen {
                            0%, 100% {
                                border-color: rgba(52, 211, 153, 0.9);
                                box-shadow: 0 0 15px rgba(52, 211, 153, 0.6), inset 0 0 12px rgba(52, 211, 153, 0.4);
                            }
                            50% {
                                border-color: rgba(255, 255, 255, 1);
                                box-shadow: 0 0 40px rgba(52, 211, 153, 1), inset 0 0 25px rgba(52, 211, 153, 0.8);
                            }
                        }
                        .animate-edge-red {
                            animation: edgePulseRed 1.1s infinite ease-in-out !important;
                        }
                        .animate-edge-green {
                            animation: edgePulseGreen 1.1s infinite ease-in-out !important;
                        }
                        #remote-mobile-reader {
                            width: 100% !important;
                            height: 340px !important;
                            max-height: 340px !important;
                            border: none !important;
                            overflow: hidden !important;
                            border-radius: 0.75rem !important;
                        }
                        #remote-mobile-reader video {
                            width: 100% !important;
                            height: 340px !important;
                            max-height: 340px !important;
                            object-fit: cover !important;
                        }
                        #remote-mobile-reader video:nth-of-type(n+2),
                        #remote-mobile-reader canvas,
                        #remote-mobile-reader img,
                        #remote-mobile-reader__scan_region svg,
                        #remote-mobile-reader__shaded_region,
                        #remote-mobile-reader div[style*="position: absolute"] {
                            display: none !important;
                        }
                        #remote-mobile-reader__scan_region {
                            border: none !important;
                            box-shadow: none !important;
                            background: transparent !important;
                        }
                    `}</style>

                    <div id="remote-mobile-reader" className="w-full h-[340px] max-h-[340px]" />

                    {/* Starting overlay (instead of a black box while the camera opens) */}
                    {cameraState === 'starting' && (
                        <div className="absolute inset-0 flex flex-col items-center justify-center gap-3 bg-black z-30 pointer-events-none">
                            <div className="h-8 w-8 rounded-full border-2 border-brand-teal/25 border-t-brand-teal animate-spin" />
                            <p className="text-xs font-semibold text-gray-400">Spouštím fotoaparát…</p>
                        </div>
                    )}

                    {/* Switch camera (only when the device has more than one) */}
                    {cameraState === 'granted' && videoDevices.length > 1 && (
                        <button
                            type="button"
                            onClick={handleSwitchCamera}
                            className="absolute top-3 right-3 z-30 flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-black/60 border border-white/15 text-white text-[11px] font-bold active:scale-95 transition"
                            aria-label="Přepnout fotoaparát"
                        >
                            <CameraIcon className="h-3.5 w-3.5" />
                            Přepnout
                        </button>
                    )}

                    {/* Camera Permission / Access Error Card Overlay */}
                    {cameraState !== 'starting' && cameraState !== 'granted' && (
                        <div className="absolute inset-2 bg-brand-darker/95 border border-amber-500/40 rounded-xl p-5 text-center flex flex-col items-center justify-center space-y-3 z-40 animate-fadeIn">
                            <div className="w-12 h-12 rounded-full bg-amber-500/15 text-amber-400 flex items-center justify-center border border-amber-500/30">
                                <CameraIcon className="w-6 h-6" />
                            </div>
                            <div className="space-y-1">
                                <h4 className="text-white font-black text-sm">
                                    {cameraState === 'denied' && "Přístup k fotoaparátu je zakázán"}
                                    {cameraState === 'insecure' && "Vyžadováno zabezpečené připojení (HTTPS)"}
                                    {cameraState === 'not_found' && "Fotoaparát nebyl nalezen"}
                                    {cameraState === 'busy' && "Fotoaparát používá jiná aplikace"}
                                    {cameraState === 'error' && "Fotoaparát nelze spustit"}
                                </h4>
                                <p className="text-xs text-gray-300 leading-relaxed max-w-xs mx-auto">
                                    {cameraState === 'denied' && (isNativeApp
                                        ? "Povolte aplikaci Gypri Dílna přístup k fotoaparátu v nastavení telefonu (Aplikace → Gypri Dílna → Oprávnění)."
                                        : "Klepněte na ikonu zámku u adresy webu, povolte fotoaparát a zkuste to znovu.")}
                                    {cameraState === 'insecure' && "Prohlížeče blokují kameru na nezabezpečených HTTP adresách."}
                                    {cameraState === 'not_found' && "Ujistěte se, že je kamera v telefonu funkční."}
                                    {cameraState === 'busy' && "Zavřete aplikaci, která kameru právě používá (fotoaparát, videohovor), a zkuste to znovu."}
                                    {cameraState === 'error' && "Zkuste to znovu. Pokud problém trvá, restartujte prohlížeč nebo aplikaci."}
                                </p>
                            </div>

                            <div className="flex flex-col items-center gap-2">
                                {cameraState !== 'insecure' && cameraState !== 'not_found' && (
                                    <button
                                        type="button"
                                        onClick={() => startCamera()}
                                        className="px-4 py-2.5 bg-brand-teal hover:bg-brand-teal-hover text-black font-extrabold text-xs rounded-xl transition active:scale-95 flex items-center gap-2"
                                    >
                                        <CameraIcon className="w-4 h-4" />
                                        <span>Zkusit znovu</span>
                                    </button>
                                )}
                                {cameraState === 'denied' && canOpenAppSettings && (
                                    <button
                                        type="button"
                                        onClick={() => (window as any).AndroidGoogleAuth.openAppSettings()}
                                        className="px-4 py-2 text-xs font-bold text-gray-300 hover:text-white transition"
                                    >
                                        Otevřít nastavení aplikace
                                    </button>
                                )}
                            </div>
                        </div>
                    )}

                    {/* Single Non-blocking Bottom Floating Scanned Feedback Toast Card */}
                    {scannedFeedback && (
                        <div 
                            onClick={() => {
                                const matchedItem = (scannedFeedback as any).item;
                                if (matchedItem && onSelectItem) {
                                    onSelectItem(matchedItem);
                                }
                            }}
                            className={`absolute bottom-3 inset-x-3 backdrop-blur-md p-3.5 rounded-2xl border shadow-2xl flex items-center justify-between z-30 transition-all cursor-pointer active:scale-95 animate-slideUp ${
                                scannedFeedback.mode === 'error'
                                    ? 'bg-rose-950/95 border-rose-500/60 text-rose-200 shadow-rose-900/40'
                                    : scannedFeedback.mode === 'pc'
                                    ? 'bg-emerald-950/95 border-emerald-500/60 text-emerald-200 shadow-emerald-900/40'
                                    : 'bg-slate-900/95 border-brand-teal/50 text-white'
                            }`}
                        >
                            <div className="flex items-center gap-3">
                                <div className={`p-2 rounded-xl flex-shrink-0 ${
                                    scannedFeedback.mode === 'error' ? 'bg-rose-500/20 text-rose-400' : 'bg-brand-teal/20 text-brand-teal'
                                }`}>
                                    {scannedFeedback.mode === 'error' ? <WarningIcon className="h-5 w-5" /> : <SuccessIcon className="h-5 w-5" />}
                                </div>
                                <div className="text-left">
                                    <p className="text-xs font-extrabold text-white line-clamp-1">{scannedFeedback.title}</p>
                                    <p className="text-[11px] font-mono text-gray-300">Lokace: <span className="text-brand-teal font-bold">{scannedFeedback.location_code}</span></p>
                                </div>
                            </div>

                            {(scannedFeedback as any).item && (
                                <span className="text-[11px] font-bold text-brand-teal bg-brand-teal/15 px-3 py-1.5 rounded-xl border border-brand-teal/30 flex items-center gap-1 flex-shrink-0">
                                    Detail →
                                </span>
                            )}
                        </div>
                    )}
                </div>
            </div>
        </div>
    );
};
