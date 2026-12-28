package gmport;

import android.util.SparseArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import com.yoyogames.runner.RunnerJNILib;
import java.util.ArrayList;
import java.util.List;

/** Gamepads: which there are, and what is pressed on them. The engine numbers their axes in the order given here. */
public final class Pads {
    private Pads() {}

    private static final class Pad {
        final List<InputDevice.MotionRange> sticks = new ArrayList<>();
        boolean hat;
    }
    private static final SparseArray<Pad> pads = new SparseArray<>();

    /** The bit the engine expects for each button a device has (the numbering of SDL's gamepads). */
    private static final int[][] BITS = {
        {KeyEvent.KEYCODE_BUTTON_A, 0}, {KeyEvent.KEYCODE_DPAD_CENTER, 0}, {KeyEvent.KEYCODE_BUTTON_B, 1}, {KeyEvent.KEYCODE_BUTTON_X, 2}, {KeyEvent.KEYCODE_BUTTON_Y, 3},
        {KeyEvent.KEYCODE_BACK, 4}, {KeyEvent.KEYCODE_BUTTON_SELECT, 4}, {KeyEvent.KEYCODE_BUTTON_MODE, 5}, {KeyEvent.KEYCODE_BUTTON_START, 6},
        {KeyEvent.KEYCODE_BUTTON_THUMBL, 7}, {KeyEvent.KEYCODE_BUTTON_THUMBR, 8}, {KeyEvent.KEYCODE_BUTTON_L1, 9}, {KeyEvent.KEYCODE_BUTTON_R1, 10},
        {KeyEvent.KEYCODE_DPAD_UP, 11}, {KeyEvent.KEYCODE_DPAD_DOWN, 12}, {KeyEvent.KEYCODE_DPAD_LEFT, 13}, {KeyEvent.KEYCODE_DPAD_RIGHT, 14},
        {KeyEvent.KEYCODE_BUTTON_L2, 15}, {KeyEvent.KEYCODE_BUTTON_R2, 16}, {KeyEvent.KEYCODE_BUTTON_C, 17}, {KeyEvent.KEYCODE_BUTTON_Z, 18}};

    private static boolean is(InputDevice d) {
        int s = d.getSources();
        return (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK || (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD;
    }

    /** The brake (left) comes before the gas (right), though Android numbers them the other way round. */
    private static int place(int axis) {
        return axis == MotionEvent.AXIS_GAS ? MotionEvent.AXIS_BRAKE : axis == MotionEvent.AXIS_BRAKE ? MotionEvent.AXIS_GAS : axis;
    }

    /** From the engine's thread, about once a second. */
    public static synchronized void look() {
        int[] ids = InputDevice.getDeviceIds();
        for (int i = pads.size() - 1; i >= 0; i--) {
            int id = pads.keyAt(i);
            if (java.util.Arrays.stream(ids).anyMatch(x -> x == id)) continue;
            pads.removeAt(i);
            RunnerJNILib.onGPDeviceRemoved(id);
            android.util.Log.i("yoyo", "GAMEPAD :: gone " + id);
        }
        for (int id : ids) {
            InputDevice d = id < 0 || pads.get(id) != null ? null : InputDevice.getDevice(id);
            if (d == null || !is(d)) continue;
            Pad p = new Pad();
            boolean x = false, y = false;
            for (InputDevice.MotionRange r : d.getMotionRanges()) {
                if ((r.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) == 0) continue;
                if (r.getAxis() == MotionEvent.AXIS_HAT_X) x = true;
                else if (r.getAxis() == MotionEvent.AXIS_HAT_Y) y = true;
                else p.sticks.add(r);
            }
            p.hat = x && y;
            p.sticks.sort((a, b) -> place(a.getAxis()) - place(b.getAxis()));
            int[] codes = new int[BITS.length];
            for (int i = 0; i < codes.length; i++) codes[i] = BITS[i][0];
            boolean[] has = d.hasKeys(codes);
            int mask = GUIDE;
            for (int i = 0; i < codes.length; i++) if (has[i]) mask |= 1 << BITS[i][1];
            pads.put(id, p);
            String about = d.getDescriptor() == null || d.getDescriptor().isEmpty() ? d.getName() : d.getDescriptor();
            RunnerJNILib.onGPDeviceAdded(id, d.getName(), about, d.getProductId(), d.getVendorId(), p.sticks.size(), p.hat ? 1 : 0, mask);
            android.util.Log.i("yoyo", String.format(java.util.Locale.ROOT, "GAMEPAD :: %d %s %04x:%04x buttons %x, %d axes, %d hats", id, d.getName(), d.getVendorId(), d.getProductId(), mask, p.sticks.size(), p.hat ? 1 : 0));
        }
        gmport.steam.ScreenPad.poll();
    }

    static synchronized void key(KeyEvent e) {
        if (pads.get(e.getDeviceId()) == null) return;
        if (e.isFromSource(InputDevice.SOURCE_GAMEPAD)) gmport.steam.ScreenPad.real();
        if (e.getAction() == KeyEvent.ACTION_DOWN) button(e.getDeviceId(), e.getKeyCode(), true);
        else if (e.getAction() == KeyEvent.ACTION_UP) button(e.getDeviceId(), e.getKeyCode(), false);
    }

    /**
     * What the game asks for as gp_select, this engine fills from "guide" of its mapping, never from "back". So every pad
     * is said to have the guide button, and SELECT (minus) is sent as that one. Checked by check_pad32.py.
     */
    public static final int GUIDE = 1 << 5;
    public static void button(int id, int code, boolean down) {
        int c = code == KeyEvent.KEYCODE_BUTTON_SELECT ? KeyEvent.KEYCODE_BUTTON_MODE : code;
        if (down) RunnerJNILib.onGPKeyDown(id, c); else RunnerJNILib.onGPKeyUp(id, c);
    }

    /** True if the event came from a gamepad's sticks. */
    static synchronized boolean move(MotionEvent e) {
        if (e.getSource() != InputDevice.SOURCE_JOYSTICK && e.getSource() != InputDevice.SOURCE_GAMEPAD) return false;
        Pad p = pads.get(e.getDeviceId());
        gmport.steam.ScreenPad.real();
        if (p == null || e.getActionMasked() != MotionEvent.ACTION_MOVE) return true;
        for (int i = 0; i < p.sticks.size(); i++) {              // every axis runs from -1 to 1, triggers too
            InputDevice.MotionRange r = p.sticks.get(i);
            RunnerJNILib.onGPNativeAxis(e.getDeviceId(), i, 2 * (e.getAxisValue(r.getAxis()) - r.getMin()) / r.getRange() - 1);
        }
        if (p.hat) RunnerJNILib.onGPNativeHat(e.getDeviceId(), 0, Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y)));
        return true;
    }
}
