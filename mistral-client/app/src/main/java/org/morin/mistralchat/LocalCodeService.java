package org.morin.mistralchat;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import org.mozilla.javascript.*;

public final class LocalCodeService extends Service {
    private final HandlerThread thread = new HandlerThread("local-code");
    private Messenger endpoint;
    @Override public void onCreate() {
        super.onCreate();
        thread.start();
        endpoint = new Messenger(new Handler(thread.getLooper(), msg -> {
            if (msg.what != 1 || msg.replyTo == null) return true;
            String code = msg.getData().getString("code", "");
            String result;
            try {
                if (code.length() > 8192) throw new IllegalArgumentException("Code too long");
                final long deadline = System.nanoTime() + 1500000000L;
                ContextFactory factory = new ContextFactory() {
                    @Override protected Context makeContext() {
                        Context cx = super.makeContext();
                        cx.setOptimizationLevel(-1);
                        cx.setInstructionObserverThreshold(1000);
                        cx.setClassShutter(name -> false);
                        return cx;
                    }
                    @Override protected void observeInstructionCount(Context cx, int n) {
                        if (System.nanoTime() > deadline) throw new Error("Execution time limit");
                    }
                };
                result = factory.call(cx -> {
                    ScriptableObject scope = cx.initSafeStandardObjects();
                    Object value = cx.evaluateString(scope, code, "local", 1, null);
                    String out = Context.toString(value);
                    if (out.length() > 12000) out = out.substring(0,12000) + " [truncated]";
                    return out;
                });
            } catch (Throwable e) {
                result = "Error: " + String.valueOf(e.getMessage());
            }
            Message response = Message.obtain(null, 2);
            Bundle data = new Bundle(); data.putString("result", result); response.setData(data);
            try { msg.replyTo.send(response); } catch (RemoteException ignored) {}
            return true;
        }));
    }
    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }
    @Override public void onDestroy() { thread.quitSafely(); super.onDestroy(); }
}
