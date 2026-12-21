import React, { useState, useRef, useEffect } from 'react';
import { LockClosedIcon, LockOpenIcon } from './icons';
import { triggerHaptic } from '../mobile';

interface SlideToUnlockButtonProps {
    onUnlock: () => Promise<void>;
    label?: string;
    className?: string;
}

export const SlideToUnlockButton: React.FC<SlideToUnlockButtonProps> = ({
    onUnlock,
    label = 'Potažením otevřít dveře',
    className = ''
}) => {
    const [dragX, setDragX] = useState<number>(0);
    const [isDragging, setIsDragging] = useState<boolean>(false);
    const [isUnlocked, setIsUnlocked] = useState<boolean>(false);
    const [isUnlockingLoading, setIsUnlockingLoading] = useState<boolean>(false);

    const trackRef = useRef<HTMLDivElement>(null);
    const startXRef = useRef<number>(0);
    const hasVibratedRef = useRef<boolean>(false);

    const unlockInFlightRef = useRef<boolean>(false);

    const handleSize = 44; // 44px circular handle

    // One easing for knob and fill so they move together. No overshoot: a curve that
    // goes past 1 makes the knob swing below 0 on the way back and clip into the left edge.
    const SETTLE_TRANSITION_MS = 450;
    const SETTLE_EASING = 'cubic-bezier(0.22, 1, 0.36, 1)';
    const RETURN_DELAY_MS = 1200; // how long the unlocked state stays visible before returning

    const getMaxSlide = () => {
        if (!trackRef.current) return 200;
        return trackRef.current.clientWidth - handleSize - 8;
    };

    const currentMax = getMaxSlide();
    const progress = currentMax > 0 ? Math.min(1, Math.max(0, dragX / currentMax)) : 0;

    // Vibration only, no sound: native haptics inside the Android app (Capacitor),
    // navigator.vibrate in mobile browsers. Desktop and iOS Safari simply do nothing.
    const triggerHapticFeedback = () => {
        triggerHaptic('success');
    };

    // Start Drag (Touch or Mouse)
    const startDrag = (clientX: number) => {
        if (isUnlocked || isUnlockingLoading || unlockInFlightRef.current) return;
        setIsDragging(true);
        hasVibratedRef.current = false;
        startXRef.current = clientX - dragX;

        // Short tick on grab. Called directly inside the touch gesture so browsers allow vibration.
        triggerHaptic('light');
    };

    const moveDrag = (clientX: number) => {
        if (!isDragging || isUnlocked || isUnlockingLoading) return;
        const max = getMaxSlide();
        const currentX = clientX - startXRef.current;
        const clampedX = Math.max(0, Math.min(currentX, max));
        setDragX(clampedX);

        if (clampedX >= max * 0.88) {
            if (!hasVibratedRef.current) {
                hasVibratedRef.current = true;
                triggerHapticFeedback();
            }
            triggerUnlock(max);
        }
    };

    const endDrag = () => {
        if (!isDragging) return;
        setIsDragging(false);
        const max = getMaxSlide();
        if (dragX < max * 0.88 && !isUnlocked) {
            setDragX(0); // Spring snap back to start
        }
    };

    // Global Event Listeners for smooth drag tracking
    useEffect(() => {
        const onMouseMove = (e: MouseEvent) => moveDrag(e.clientX);
        const onMouseUp = () => endDrag();
        const onTouchMove = (e: TouchEvent) => moveDrag(e.touches[0].clientX);
        const onTouchEnd = () => endDrag();

        if (isDragging) {
            window.addEventListener('mousemove', onMouseMove);
            window.addEventListener('mouseup', onMouseUp);
            window.addEventListener('touchmove', onTouchMove, { passive: true });
            window.addEventListener('touchend', onTouchEnd);
        }

        return () => {
            window.removeEventListener('mousemove', onMouseMove);
            window.removeEventListener('mouseup', onMouseUp);
            window.removeEventListener('touchmove', onTouchMove);
            window.removeEventListener('touchend', onTouchEnd);
        };
    }, [isDragging, dragX]);

    const triggerUnlock = async (maxPos: number) => {
        // Several move events can arrive before React re-renders; only unlock once.
        if (unlockInFlightRef.current) return;
        unlockInFlightRef.current = true;
        setIsDragging(false);
        setDragX(maxPos);
        setIsUnlocked(true);
        setIsUnlockingLoading(true);

        try {
            await onUnlock();
        } catch (err) {
            console.error('Unlock error:', err);
        } finally {
            setIsUnlockingLoading(false);
            // Hold the unlocked state briefly, then glide back to the start.
            setTimeout(() => {
                setIsUnlocked(false);
                setDragX(0);
                setTimeout(() => { unlockInFlightRef.current = false; }, SETTLE_TRANSITION_MS);
            }, RETURN_DELAY_MS);
        }
    };

    return (
        <div className={`w-full min-w-[240px] sm:min-w-[320px] md:min-w-[360px] max-w-md shrink-0 select-none ${className}`}>
            {/* Slide-to-Unlock Round Pill Track */}
            <div
                ref={trackRef}
                className={`relative w-full h-[52px] min-w-[240px] sm:min-w-[320px] md:min-w-[360px] rounded-full p-1 flex items-center select-none overflow-hidden transition-colors duration-300 border ${
                    isUnlocked
                        ? 'bg-emerald-950/40 border-emerald-500/40'
                        : 'bg-[#181d24] border-[#3aa398]/30'
                }`}
            >
                {/* Active Fill Trail */}
                <div
                    className={`absolute left-1 top-1 bottom-1 rounded-full ${
                        isUnlocked ? 'bg-emerald-500/25' : 'bg-[#3aa398]/20'
                    }`}
                    style={{
                        width: `${dragX + handleSize}px`,
                        transition: isDragging
                            ? 'background-color 0.3s'
                            : `width ${SETTLE_TRANSITION_MS}ms ${SETTLE_EASING}, background-color 0.3s`
                    }}
                />

                {/* Label & Chevron Guide */}
                {!isUnlocked && (
                    <div 
                        className="absolute inset-0 flex items-center justify-center pointer-events-none pl-14 pr-4"
                        style={{ opacity: Math.max(0, 1 - progress * 1.8) }}
                    >
                        <div className="flex items-center gap-1.5 font-bold text-xs tracking-wide text-gray-300 whitespace-nowrap overflow-hidden">
                            <span className="whitespace-nowrap">{label}</span>
                            <span className="text-[#3aa398] font-mono font-black whitespace-nowrap">›››</span>
                        </div>
                    </div>
                )}

                {/* Circular Slider Handle Button */}
                <div
                    onMouseDown={(e) => startDrag(e.clientX)}
                    onTouchStart={(e) => startDrag(e.touches[0].clientX)}
                    style={{
                        transform: `translateX(${dragX}px)`,
                        transition: isDragging
                            ? 'background-color 0.3s'
                            : `transform ${SETTLE_TRANSITION_MS}ms ${SETTLE_EASING}, background-color 0.3s`
                    }}
                    className={`relative z-10 w-[44px] h-[44px] rounded-full flex items-center justify-center cursor-grab active:cursor-grabbing shrink-0 touch-none ${
                        isUnlocked
                            ? 'bg-emerald-400 text-black'
                            : 'bg-[#3aa398] text-black hover:bg-[#46c2b5]'
                    }`}
                >
                    {isUnlocked ? (
                        <LockOpenIcon className="h-5 w-5 text-black stroke-[2.5]" />
                    ) : (
                        <LockClosedIcon className="h-5 w-5 text-black" />
                    )}
                </div>
            </div>
        </div>
    );
};
