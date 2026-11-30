package dev.posedmcp.a11y;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/** Fixture component so the production AccessibilityBridge can attach on a test device. */
public final class PosEdAccessibilityService extends AccessibilityService {
    @Override
    protected void onServiceConnected() { AccessibilityBridge.attach(this); }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        AccessibilityBridge.detach(this);
        super.onDestroy();
    }
}
