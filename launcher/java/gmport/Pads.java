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

    /**
     * The engine takes six axes: both sticks, then the left and the right trigger, and knows the triggers by nothing else.
     * So every pad is given six. What a pad lacks stays at rest; a trigger that is only a button moves its axis.
     */
    static final int AXES = 6, LEFT = 4, RIGHT = 5;
    private static final class Pad {
        final List<List<InputDevice.MotionRange>> axes = new ArrayList<>();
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

    private static InputDevice.MotionRange range(InputDevice d, int axis) {
        for (InputDevice.MotionRange r : d.getMotionRanges())
            if (r.getAxis() == axis && (r.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) != 0 && r.getRange() > 0) return r;
        return null;
    }

    private static List<InputDevice.MotionRange> ranges(InputDevice d, int... axes) {
        List<InputDevice.MotionRange> l = new ArrayList<>();
        for (int a : axes) { InputDevice.MotionRange r = range(d, a); if (r != null) l.add(r); }
        return l;
    }

    /** Which of the device's axes is which of the engine's six. */
    private static Pad read(InputDevice d) {
        Pad p = new Pad();
        p.hat = range(d, MotionEvent.AXIS_HAT_X) != null && range(d, MotionEvent.AXIS_HAT_Y) != null;
        List<InputDevice.MotionRange> left = ranges(d, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE), right = ranges(d, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
        InputDevice.MotionRange z = range(d, MotionEvent.AXIS_Z), rz = range(d, MotionEvent.AXIS_RZ);
        boolean second = range(d, MotionEvent.AXIS_RX) != null && range(d, MotionEvent.AXIS_RY) != null;
        // Z and RZ are the right stick, unless there is another one and they cannot go below zero: then they are the triggers.
        boolean triggers = second && left.isEmpty() && right.isEmpty() && z != null && rz != null && z.getMin() >= 0 && rz.getMin() >= 0;
        if (triggers) { left = ranges(d, MotionEvent.AXIS_Z); right = ranges(d, MotionEvent.AXIS_RZ); }
        boolean first = z != null && rz != null && !triggers;
        p.axes.add(ranges(d, MotionEvent.AXIS_X));
        p.axes.add(ranges(d, MotionEvent.AXIS_Y));
        p.axes.add(ranges(d, first ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX));
        p.axes.add(ranges(d, first ? MotionEvent.AXIS_RZ : MotionEvent.AXIS_RY));
        p.axes.add(left);
        p.axes.add(right);
        return p;
    }

    /**
     * Tells the engine about a pad. Its description begins with the vendor, which the native part reads back from the
     * GUID to choose the pictures of the buttons. An axis not heard of yet counts as its middle, for a trigger that
     * would be "pressed", so say at once where each one rests.
     */
    public static void add(int id, String name, String about, int vendor, int product, boolean hat, int mask) {
        RunnerJNILib.onGPDeviceAdded(id, name, String.format(java.util.Locale.ROOT, "%04x%04x %s", vendor, product, about), product, vendor, AXES, hat ? 1 : 0, mask | GUIDE);
        for (int i = 0; i < AXES; i++) RunnerJNILib.onGPNativeAxis(id, i, i < LEFT ? 0 : -1);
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
            Pad p = read(d);
            int[] codes = new int[BITS.length];
            for (int i = 0; i < codes.length; i++) codes[i] = BITS[i][0];
            boolean[] has = d.hasKeys(codes);
            int mask = 0;
            for (int i = 0; i < codes.length; i++) if (has[i]) mask |= 1 << BITS[i][1];
            pads.put(id, p);
            String about = d.getDescriptor() == null || d.getDescriptor().isEmpty() ? d.getName() : d.getDescriptor();
            add(id, d.getName(), about, d.getVendorId(), d.getProductId(), p.hat, mask);
            android.util.Log.i("yoyo", String.format(java.util.Locale.ROOT, "GAMEPAD :: %d %s %04x:%04x buttons %x, %d axes, triggers %s, %d hats", id, d.getName(), d.getVendorId(), d.getProductId(), mask,
                    d.getMotionRanges().size(), p.axes.get(LEFT).isEmpty() ? "are buttons" : "are axes", p.hat ? 1 : 0));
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
    public static synchronized void button(int id, int code, boolean down) {
        int c = code == KeyEvent.KEYCODE_BUTTON_SELECT ? KeyEvent.KEYCODE_BUTTON_MODE : code;
        if (down) RunnerJNILib.onGPKeyDown(id, c); else RunnerJNILib.onGPKeyUp(id, c);
        int axis = code == KeyEvent.KEYCODE_BUTTON_L2 ? LEFT : code == KeyEvent.KEYCODE_BUTTON_R2 ? RIGHT : -1;
        if (axis < 0) return;
        Pad p = pads.get(id);
        if (p == null || p.axes.get(axis).isEmpty()) RunnerJNILib.onGPNativeAxis(id, axis, down ? 1 : -1);
    }

    /** True if the event came from a gamepad's sticks. */
    static synchronized boolean move(MotionEvent e) {
        if (e.getSource() != InputDevice.SOURCE_JOYSTICK && e.getSource() != InputDevice.SOURCE_GAMEPAD) return false;
        Pad p = pads.get(e.getDeviceId());
        gmport.steam.ScreenPad.real();
        if (p == null || e.getActionMasked() != MotionEvent.ACTION_MOVE) return true;
        for (int i = 0; i < AXES; i++) {                         // every axis runs from -1 to 1, triggers too
            float most = -2;
            for (InputDevice.MotionRange r : p.axes.get(i)) most = Math.max(most, 2 * (e.getAxisValue(r.getAxis()) - r.getMin()) / r.getRange() - 1);
            if (most > -2) RunnerJNILib.onGPNativeAxis(e.getDeviceId(), i, most);
        }
        if (p.hat) RunnerJNILib.onGPNativeHat(e.getDeviceId(), 0, Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y)));
        return true;
    }
}
