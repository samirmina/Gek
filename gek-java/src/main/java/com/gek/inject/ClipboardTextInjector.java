package com.gek.inject;

import com.gek.core.PlatformSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ClipboardTextInjector implements TextInjector {
    private static final Logger log = LoggerFactory.getLogger(ClipboardTextInjector.class);
    private final String method;

    public ClipboardTextInjector() { this.method = detectMethod(); }

    @Override public String name() { return method; }

    @Override public boolean inject(String text) {
        if (text == null || text.isEmpty()) { log.debug("inject called with empty/null text method={}", method); return false; }
        log.debug("inject: method={} length={} preview='{}...'", method, text.length(), text.substring(0, Math.min(50, text.length())));
        try {
            boolean result = switch (method) {
                case "windows-robot-clipboard" -> pasteWindowsRobot(text);
                case "wl-copy+ydotool" -> pasteLinux(text, List.of("wl-copy"), List.of("ydotool","key","29:1","47:1","47:0","29:0"));
                case "wl-copy+clipboard-only" -> { copyLinux(text, List.of("wl-copy")); yield true; }
                case "xclip+xdotool" -> pasteLinux(text, List.of("xclip","-selection","clipboard"), List.of("xdotool","key","--clearmodifiers","ctrl+v"));
                case "xclip+clipboard-only" -> { copyLinux(text, List.of("xclip","-selection","clipboard")); yield true; }
                case "awt-clipboard" -> { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null); yield true; }
                default -> false;
            };
            log.debug("inject completed: method={} result={}", method, result);
            return result;
        } catch (Exception e) {
            log.error("inject failed ({}): {}", method, e.getMessage(), e);
            return false;
        }
    }

    private static String detectMethod() {
        if (PlatformSupport.isWindows()) return "windows-robot-clipboard";
        if (PlatformSupport.commandExists("wl-copy") && PlatformSupport.commandExists("ydotool")) return "wl-copy+ydotool";
        if (PlatformSupport.commandExists("xclip") && PlatformSupport.commandExists("xdotool")) return "xclip+xdotool";
        if (PlatformSupport.commandExists("wl-copy")) return "wl-copy+clipboard-only";
        if (PlatformSupport.commandExists("xclip")) return "xclip+clipboard-only";
        if (!GraphicsEnvironment.isHeadless()) return "awt-clipboard";
        return "none";
    }

    private boolean pasteWindowsRobot(String text) throws Exception {
        log.debug("pasteWindowsRobot: length={}", text.length());
        Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
        Transferable old = null; try { old = cb.getContents(null); } catch (Exception ignored) {}
        String oldStr = null;
        if (old != null) try { if (old.isDataFlavorSupported(DataFlavor.stringFlavor)) oldStr = (String) old.getTransferData(DataFlavor.stringFlavor); } catch (Exception ignored) {}
        cb.setContents(new StringSelection(text), null);
        Thread.sleep(30);
        Robot r = new Robot(); r.setAutoDelay(10);
        r.keyPress(KeyEvent.VK_CONTROL); r.keyPress(KeyEvent.VK_V); r.keyRelease(KeyEvent.VK_V); r.keyRelease(KeyEvent.VK_CONTROL);
        Thread.sleep(70);
        try { if (oldStr != null) cb.setContents(new StringSelection(oldStr), null); } catch (Exception ignored) {}
        return true;
    }

    private boolean pasteLinux(String text, List<String> copyCmd, List<String> pasteCmd) throws Exception {
        log.debug("pasteLinux: copyCmd={} pasteCmd={}", copyCmd, pasteCmd);
        copyLinux(text, copyCmd);
        Thread.sleep(40);
        Process p = new ProcessBuilder(pasteCmd).redirectErrorStream(true).start();
        int code = p.waitFor();
        log.debug("pasteLinux completed: exitCode={}", code);
        return code == 0;
    }
    private void copyLinux(String text, List<String> copyCmd) throws Exception {
        log.debug("copyLinux: cmd={}", copyCmd);
        Process p = new ProcessBuilder(copyCmd).redirectErrorStream(true).start();
        p.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        p.waitFor();
    }

    public static TextInjector forPlatform() { return new ClipboardTextInjector(); }
}