package com.littlesauce.assistbridge;

import android.accessibilityservice.AccessibilityService;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * 长按电源键 1 秒 -> 直接出现 ChatGPT 语音助手（不闪 YOYO、不拉控制中心）。
 *
 * 前提：系统设置 invoke_hivoice_keypress_type = none（荣耀不再启动 YOYO）。
 * 流程：用 Shizuku（shell 身份）起 `logcat -s WindowManager:I` 持续读日志，
 *       看到 "PowerKey onLongPress" 就用 shell 执行 `input keyevent KEYCODE_ASSIST`，
 *       系统 AssistManager 会把请求交给当前 VoiceInteractionService（ChatGPT）。
 *
 * 旧的“YOYO 窗口 -> 控制中心磁贴”逻辑保留为兜底。
 */
public class BridgeService extends AccessibilityService {

    private static final String TAG = "AssistBridge";
    private static final String YOYO_PKG = "com.hihonor.magicvoice";
    private static final int SHIZUKU_REQ = 1001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private IShizukuService svc;
    private Thread watcher;
    private long lastAssist = 0L;

    // 兜底流程状态
    private long lastTrigger = 0L;
    private boolean busy = false;
    private boolean clicked = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(TAG, "service connected");
        ensureShizuku();
    }

    private void ensureShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                Log.i(TAG, "shizuku binder not alive, retry in 5s");
                handler.postDelayed(this::ensureShizuku, 5000);
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Log.i(TAG, "shizuku permission not granted, requesting");
                Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> {
                    Log.i(TAG, "shizuku permission result: " + grantResult);
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        startWatcher();
                    }
                });
                Shizuku.requestPermission(SHIZUKU_REQ);
                handler.postDelayed(this::ensureShizuku, 5000);
                return;
            }
            startWatcher();
            handler.postDelayed(this::ensureShizuku, 8000);
        } catch (Throwable t) {
            Log.w(TAG, "ensureShizuku failed", t);
            handler.postDelayed(this::ensureShizuku, 5000);
        }
    }

    private void startWatcher() {
        if (watcher != null) return;
        watcher = new Thread(() -> {
            Log.i(TAG, "logcat watcher starting");
            try {
                svc = IShizukuService.Stub.asInterface(Shizuku.getBinder());
                IRemoteProcess p = svc.newProcess(
                        new String[]{"sh", "-c", "logcat -v brief -s WindowManager:I"},
                        null, null);
                ParcelFileDescriptor pfd = p.getInputStream();
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(pfd)));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("PowerKey onLongPress")) {
                        Log.i(TAG, "long press seen: " + line.trim());
                        triggerAssist();
                    }
                }
                Log.i(TAG, "logcat watcher ended");
            } catch (Throwable t) {
                Log.w(TAG, "watcher died", t);
            }
            watcher = null;
            handler.postDelayed(this::ensureShizuku, 5000);
        }, "shizuku-logcat");
        watcher.start();
    }

    private void triggerAssist() {
        long now = SystemClock.uptimeMillis();
        if (now - lastAssist < 1500L) return;
        lastAssist = now;
        try {
            IShizukuService s = svc != null ? svc : IShizukuService.Stub.asInterface(Shizuku.getBinder());
            s.newProcess(new String[]{"sh", "-c", "input keyevent KEYCODE_ASSIST"}, null, null);
            Log.i(TAG, "injected KEYCODE_ASSIST");
        } catch (Throwable t) {
            Log.w(TAG, "inject failed", t);
        }
    }

    // ---------- 兜底：YOYO 窗口 -> 控制中心磁贴 ----------
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;
        if (!YOYO_PKG.contentEquals(event.getPackageName())) return;

        long now = SystemClock.uptimeMillis();
        if (busy || now - lastTrigger < 2500L) return;
        lastTrigger = now;
        busy = true;
        Log.i(TAG, "YOYO window detected, className=" + event.getClassName());

        clicked = false;
        handler.postDelayed(this::closeYoyo, 600);
        handler.postDelayed(this::openControlCenter, 1300);
        handler.postDelayed(this::clickTileStep, 1900);
        handler.postDelayed(this::clickTileStep, 2500);
        handler.postDelayed(this::clickTileStep, 3100);
        handler.postDelayed(this::clickTileStep, 3700);
        handler.postDelayed(this::clickTileStep, 4300);
        handler.postDelayed(this::clickTileStep, 4900);
        handler.postDelayed(() -> { clicked = false; busy = false; }, 5600);
    }

    private void closeYoyo() {
        performGlobalAction(GLOBAL_ACTION_BACK);
    }

    private void openControlCenter() {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
    }

    private void clickTileStep() {
        if (clicked) return;
        if (clickTileByNode()) {
            clicked = true;
            Log.i(TAG, "ChatGPT tile clicked via node");
        } else {
            Log.i(TAG, "ChatGPT tile node not found");
        }
    }

    private boolean clickTileByNode() {
        try {
            List<AccessibilityWindowInfo> wins = getWindows();
            for (AccessibilityWindowInfo win : wins) {
                AccessibilityNodeInfo root = win.getRoot();
                if (root == null) continue;
                AccessibilityNodeInfo hit = findChatgpt(root, 0);
                if (hit == null) continue;

                AccessibilityNodeInfo t = hit;
                while (t != null && !t.isClickable()) {
                    t = t.getParent();
                }
                if (t == null) t = hit;
                if (t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.i(TAG, "clicked node text=" + t.getText() + " desc=" + t.getContentDescription());
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "node search failed", t);
        }
        return false;
    }

    private AccessibilityNodeInfo findChatgpt(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 25) return null;
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if (containsChatgpt(text) || containsChatgpt(desc)) {
            return node;
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo r = findChatgpt(child, depth + 1);
            if (r != null) return r;
        }
        return null;
    }

    private boolean containsChatgpt(CharSequence cs) {
        return cs != null && cs.toString().toLowerCase().contains("chatgpt");
    }

    @Override
    public void onInterrupt() {
        Log.i(TAG, "interrupted");
    }
}
