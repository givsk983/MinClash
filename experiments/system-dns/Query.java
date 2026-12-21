package io.minclash.dnslab;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.StrictMode;
import java.net.InetAddress;
import java.util.Arrays;

/** Two independently installed APKs. No network selection or custom resolver. */
public final class Query extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String name = intent.getStringExtra("name");
        if (name == null || !java.util.List.of("example.com","example.org","example.net","www.example.com","www.example.org").contains(name) && !name.matches("[a-z0-9-]{1,48}\\.test")) return;
        StrictMode.ThreadPolicy old = StrictMode.allowThreadDiskReads();
        long start = System.nanoTime();
        String result;
        try {
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder().permitNetwork().build());
            result = Arrays.toString(InetAddress.getAllByName(name));
        } catch (Exception e) {
            result = e.getClass().getSimpleName();
        } finally {
            StrictMode.setThreadPolicy(old);
        }
        setResultData("uid=" + Process.myUid() + " ms=" + (System.nanoTime()-start)/1000000 + " " + result);
    }
    /** Run from the foreground on ROMs that block background receivers. */
    public static final class Foreground extends android.app.Activity {
        @Override protected void onCreate(android.os.Bundle state) {
            super.onCreate(state);
            var view = new android.widget.TextView(this);
            view.setText("MinClash DNS test");
            setContentView(view);
            view.postDelayed(() -> new Thread(() -> {
                String name = getIntent().getStringExtra("name");
                if (!java.util.List.of("example.com","example.org","example.net").contains(name)) return;
                long start = System.nanoTime();
                String answer;
                try { answer = Arrays.toString(InetAddress.getAllByName(name)); }
                catch (Exception e) { answer = e.toString(); }
                String result = Process.myUid()+" "+name+" ms="+(System.nanoTime()-start)/1000000+" "+answer;
                android.util.Log.i("MinClashDnsLab", result);
                runOnUiThread(() -> view.setText(result));
            }).start(), 400);
        }
    }
}
