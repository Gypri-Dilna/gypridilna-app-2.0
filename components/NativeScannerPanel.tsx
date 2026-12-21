import React, { useEffect, useRef, useState } from 'react';
import { CameraIcon, SearchIcon, WarningIcon } from './icons';
import { InventoryItem } from '../types';
import { openNativeScanner, syncNativePairedPcSession } from '../mobile';

interface NativeScannerPanelProps {
    onLookupItem: (qrPayload: string) => Promise<InventoryItem | null>;
    onSelectItem?: (item: InventoryItem) => void;
}

/**
 * Scanner tab inside the Android app: the camera runs in the native scanner screen
 * (faster and more reliable than the WebView camera). Results come back through
 * window.gypriOpenScannedCode in App.tsx.
 */
export const NativeScannerPanel: React.FC<NativeScannerPanelProps> = ({ onLookupItem, onSelectItem }) => {
    const [manualCode, setManualCode] = useState('');
    const [errorMsg, setErrorMsg] = useState<string | null>(null);
    const openedRef = useRef(false);

    useEffect(() => {
        // Hand over a PC pairing made earlier in the web scanner.
        const paired = localStorage.getItem('gypri_paired_pc_session');
        if (paired) syncNativePairedPcSession(paired);

        if (!openedRef.current) {
            openedRef.current = true;
            openNativeScanner();
        }
    }, []);

    const handleManualSearch = async (e: React.FormEvent) => {
        e.preventDefault();
        const code = manualCode.trim();
        if (!code) return;
        setErrorMsg(null);
        const item = await onLookupItem(code);
        if (item) {
            onSelectItem?.(item);
        } else {
            setErrorMsg(`Položka s kódem "${code}" nebyla nalezena.`);
        }
    };

    return (
        <div className="max-w-md mx-auto space-y-4 font-sans animate-fadeIn">
            <button
                type="button"
                onClick={openNativeScanner}
                className="w-full bg-brand-dark border border-brand-border rounded-2xl p-6 flex flex-col items-center gap-4 active:scale-[0.99] transition"
            >
                <div className="w-16 h-16 rounded-2xl bg-brand-teal/15 text-brand-teal flex items-center justify-center">
                    <CameraIcon className="h-8 w-8" />
                </div>
                <div className="text-center space-y-1">
                    <div className="text-base font-extrabold text-white">Otevřít skener</div>
                    <p className="text-xs text-gray-400 leading-relaxed">
                        Režim „Na telefonu“ otevře naskenovanou položku, režim „Do PC“ ji pošle na spárovaný počítač.
                    </p>
                </div>
            </button>

            <form onSubmit={handleManualSearch} className="flex gap-2">
                <div className="relative flex-1">
                    <SearchIcon className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-gray-400" />
                    <input
                        type="text"
                        value={manualCode}
                        onChange={(e) => setManualCode(e.target.value)}
                        placeholder="Zadat kód ručně"
                        className="w-full pl-10 pr-3 py-3 bg-brand-darker border border-brand-border rounded-xl text-sm text-white placeholder-gray-500 focus:outline-none focus:border-brand-teal font-mono"
                    />
                </div>
                <button
                    type="submit"
                    className="px-4 bg-brand-teal hover:bg-brand-teal-hover text-black font-bold rounded-xl text-sm transition"
                >
                    Hledat
                </button>
            </form>

            {errorMsg && (
                <div className="p-3 bg-rose-500/10 border border-rose-500/30 rounded-xl text-rose-400 text-xs flex items-center gap-2">
                    <WarningIcon className="h-4 w-4 flex-shrink-0" />
                    <span>{errorMsg}</span>
                </div>
            )}
        </div>
    );
};
