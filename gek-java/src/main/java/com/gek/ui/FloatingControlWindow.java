package com.gek.ui;

import com.gek.core.PlatformSupport;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;

/**
 * Minimal always-on-top non-activating floating control (Windows voice-typing style):
 * compact status + mode actions. Never steals focus from the external caret target.
 */
public class FloatingControlWindow extends JWindow {
    public enum Mode { VOICE_TYPING, LIVE_MIC, PLAYBACK_TRANSCRIBE }

    @FunctionalInterface public interface ModeAction { void onSelect(Mode mode); }

    private final JLabel status = new JLabel("Ready");
    private final JLabel micIndicator = new JLabel("Mic Off");
    private final JPanel micDot = new JPanel();
    private final JToggleButton voiceBtn = new JToggleButton("Voice");
    private final JToggleButton liveBtn = new JToggleButton("Live");
    private final JToggleButton playBtn = new JToggleButton("Playback");
    private final ButtonGroup group = new ButtonGroup();
    private ModeAction action;
    private Point dragOffset;

    public FloatingControlWindow(Window owner) {
        super(owner);
        setAlwaysOnTop(true);
        setFocusableWindowState(false);
        setAutoRequestFocus(false);
        setType(Type.UTILITY);

        JPanel root = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(28, 30, 34, 242));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
                g2.setColor(new Color(85, 90, 100, 170));
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);
                g2.dispose();
            }
        };
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 8));

        micDot.setOpaque(true);
        micDot.setBackground(new Color(140, 140, 140));
        micDot.setPreferredSize(new Dimension(8, 8));
        micDot.setMaximumSize(new Dimension(8, 8));
        micDot.setBorder(BorderFactory.createEmptyBorder());
        micIndicator.setForeground(new Color(190, 195, 200));
        micIndicator.setFont(micIndicator.getFont().deriveFont(Font.BOLD, 10f));
        micIndicator.setToolTipText("Shows whether GEK is using the microphone");

        JPanel micPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        micPanel.setOpaque(false);
        micPanel.add(micDot);
        micPanel.add(micIndicator);

        status.setForeground(new Color(240, 242, 245));
        status.setFont(status.getFont().deriveFont(Font.BOLD, 11f));
        status.setPreferredSize(new Dimension(132, 20));

        JPanel left = new JPanel();
        left.setOpaque(false);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        micPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        status.setAlignmentX(Component.LEFT_ALIGNMENT);
        left.add(micPanel);
        left.add(status);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        buttons.setOpaque(false);
        for (JToggleButton b : new JToggleButton[]{voiceBtn, liveBtn, playBtn}) {
            styleToggle(b);
            buttons.add(b);
        }
        group.add(voiceBtn); group.add(liveBtn); group.add(playBtn);

        voiceBtn.setToolTipText("Voice typing (mic → focused text field)");
        liveBtn.setToolTipText("Live mic transcription/translation");
        playBtn.setToolTipText("Transcribe playback/system audio");

        voiceBtn.addActionListener(e -> fire(Mode.VOICE_TYPING, voiceBtn.isSelected()));
        liveBtn.addActionListener(e -> fire(Mode.LIVE_MIC, liveBtn.isSelected()));
        playBtn.addActionListener(e -> fire(Mode.PLAYBACK_TRANSCRIBE, playBtn.isSelected()));

        JButton close = new JButton("×");
        close.setMargin(new Insets(0, 6, 0, 6));
        close.setFocusable(false);
        close.setFocusPainted(false);
        close.setBorderPainted(false);
        close.setContentAreaFilled(false);
        close.setForeground(new Color(190, 195, 200));
        close.setToolTipText("Hide overlay");
        close.addActionListener(e -> setVisible(false));

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        right.setOpaque(false);
        right.add(close);

        root.add(left, BorderLayout.WEST);
        root.add(buttons, BorderLayout.CENTER);
        root.add(right, BorderLayout.EAST);

        MouseAdapter drag = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { dragOffset = e.getPoint(); }
        };
        MouseMotionAdapter move = new MouseMotionAdapter() {
            @Override public void mouseDragged(MouseEvent e) {
                if (dragOffset != null) {
                    Point p = e.getLocationOnScreen();
                    setLocation(p.x - dragOffset.x, p.y - dragOffset.y);
                }
            }
        };
        root.addMouseListener(drag); root.addMouseMotionListener(move);
        status.addMouseListener(drag); status.addMouseMotionListener(move);

        setContentPane(root);
        try { setBackground(new Color(0, 0, 0, 0)); } catch (Throwable ignored) {}
        pack();
        positionTopCenter();
    }

    private static void styleToggle(JToggleButton b) {
        b.setMargin(new Insets(2, 10, 2, 10));
        b.setFocusPainted(false);
        b.setFocusable(false);
        b.setFont(b.getFont().deriveFont(Font.PLAIN, 11f));
        b.setBackground(new Color(52, 56, 62));
        b.setForeground(new Color(230, 232, 236));
        b.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(90, 96, 104), 1, true),
                BorderFactory.createEmptyBorder(2, 8, 2, 8)));
        b.addChangeListener(e -> {
            if (b.isSelected()) {
                b.setBackground(new Color(60, 120, 210));
                b.setForeground(Color.WHITE);
                b.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(120, 170, 255), 1, true),
                        BorderFactory.createEmptyBorder(2, 8, 2, 8)));
            } else {
                b.setBackground(new Color(52, 56, 62));
                b.setForeground(new Color(230, 232, 236));
                b.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(90, 96, 104), 1, true),
                        BorderFactory.createEmptyBorder(2, 8, 2, 8)));
            }
        });
    }

    private void fire(Mode mode, boolean selected) {
        if (!selected) {
            if (action != null) action.onSelect(null);
            setStatusText("Ready");
            return;
        }
        if (mode == Mode.VOICE_TYPING) { liveBtn.setSelected(false); playBtn.setSelected(false); }
        else if (mode == Mode.LIVE_MIC) { voiceBtn.setSelected(false); playBtn.setSelected(false); }
        else if (mode == Mode.PLAYBACK_TRANSCRIBE) { voiceBtn.setSelected(false); liveBtn.setSelected(false); }
        if (action != null) action.onSelect(mode);
    }

    public void setModeAction(ModeAction action) { this.action = action; }

    public void setActiveMode(Mode mode) {
        SwingUtilities.invokeLater(() -> {
            group.clearSelection();
            if (mode == Mode.VOICE_TYPING) voiceBtn.setSelected(true);
            else if (mode == Mode.LIVE_MIC) liveBtn.setSelected(true);
            else if (mode == Mode.PLAYBACK_TRANSCRIBE) playBtn.setSelected(true);
            if (mode == null) { setStatusText("Ready"); setMicActive(false, null); }
        });
    }

    public void clearActive() { setActiveMode(null); }

    /** Customer-facing mic/capture indicator; never relies on console logs. */
    public void setMicActive(boolean active, String sourceLabel) {
        SwingUtilities.invokeLater(() -> {
            String label = (sourceLabel == null || sourceLabel.isBlank()) ? "Mic" : sourceLabel.trim();
            if (active) {
                micDot.setBackground(new Color(220, 70, 70));
                micIndicator.setForeground(new Color(255, 170, 170));
                micIndicator.setText(label + " On");
                micIndicator.setToolTipText(label + " is active");
            } else {
                micDot.setBackground(new Color(140, 140, 140));
                micIndicator.setForeground(new Color(190, 195, 200));
                micIndicator.setText(label + " Off");
                micIndicator.setToolTipText(label + " is off");
            }
            pack();
        });
    }

    public void setStatusText(String text) {
        SwingUtilities.invokeLater(() -> {
            String t = text == null ? "Ready" : text.trim();
            status.setToolTipText(text);
            if (t.length() > 28) t = t.substring(0, 27) + "…";
            status.setText(t.isEmpty() ? "Ready" : t);
            pack();
        });
    }

    private void positionTopCenter() {
        try {
            GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
            Rectangle b = gd.getDefaultConfiguration().getBounds();
            Insets in = Toolkit.getDefaultToolkit().getScreenInsets(gd.getDefaultConfiguration());
            int x = b.x + (b.width - getWidth()) / 2;
            int y = b.y + in.top + 12;
            setLocation(x, y);
        } catch (Exception ignored) { setLocationRelativeTo(null); }
    }

    @Override
    public void addNotify() {
        super.addNotify();
        applyNonActivatingStyleIfWindows();
    }

    /** Best-effort: never steal focus from the external caret target on Windows. */
    private void applyNonActivatingStyleIfWindows() {
        if (!PlatformSupport.isWindows()) return;
        try {
            Pointer p = Native.getComponentPointer(this);
            if (p == null || Pointer.nativeValue(p) == 0) return;
            WinDef.HWND hwnd = new WinDef.HWND(p);
            final int GWL_EXSTYLE = -20;
            final int WS_EX_NOACTIVATE = 0x08000000;
            final int WS_EX_TOOLWINDOW = 0x00000080;
            final int WS_EX_TOPMOST = 0x00000008;
            int ex = User32.INSTANCE.GetWindowLong(hwnd, GWL_EXSTYLE);
            int want = ex | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST;
            if (want != ex) User32.INSTANCE.SetWindowLong(hwnd, GWL_EXSTYLE, want);
            try {
                final int HWND_TOPMOST = -1;
                final int SWP_NOMOVE = 0x0002;
                final int SWP_NOSIZE = 0x0001;
                final int SWP_NOACTIVATE = 0x0010;
                final int SWP_SHOWWINDOW = 0x0040;
                User32.INSTANCE.SetWindowPos(hwnd, new WinDef.HWND(Pointer.createConstant(HWND_TOPMOST)),
                        0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {
            // non-fatal; Swing focusableWindowState(false) remains as fallback
        }
    }
}
