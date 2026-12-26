package cc.huxiao.wol;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.*;

import com.matrix.prismal.PrismalFrameLayout;
import com.matrix.prismal.PrismalLiquidGlass;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import java.util.regex.*;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

// v1.1 UI redesign (Gemini-assisted): liquid-glass (Prismal), tiger-amber hero
// button, 2x2 action grid, terminal log, dark/light follow system, edge-to-edge.
// Wake logic below UI section is unchanged from v1.0 (device-tested).
public class MainActivity extends Activity {
    EditText etAddr, etUser, etPass, etMac, etPcIp;
    TextView tvLog;
    SharedPreferences sp;
    boolean dark;

    int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density); }
    int cText(){ return dark?0xFFF3F4F6:0xFF111827; }
    int cMuted(){ return dark?0xFF9CA3AF:0xFF4B5563; }
    int cAccent(){ return dark?0xFFFF8833:0xFFFF6B00; }

    GradientDrawable roundGrad(int[] colors,int radius,int stroke){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);
        g.setCornerRadius(dp(radius));
        if(stroke!=0) g.setStroke(Math.max(1,dp(1)),stroke);
        return g;
    }
    GradientDrawable glassBg(int radius){
        return roundGrad(dark?new int[]{0xB32A3358,0x99141B36}:new int[]{0xCCFFFFFF,0x99FFF1E6},
            radius, dark?0x55FFFFFF:0xAAFFFFFF);
    }
    GradientDrawable accentBg(int radius){
        return roundGrad(new int[]{0xFFFF8A3D,0xFFFF5E00},radius,0x88FFFFFF);
    }
    android.graphics.drawable.Drawable meshBg(){
        GradientDrawable base=roundGrad(dark?new int[]{0xFF141B36,0xFF0B0F19,0xFF241430}
            :new int[]{0xFFFFE3CC,0xFFF0F4F8,0xFFEADFFF},0,0);
        GradientDrawable b1=new GradientDrawable(); b1.setShape(GradientDrawable.OVAL);
        b1.setGradientType(GradientDrawable.RADIAL_GRADIENT); b1.setGradientRadius(dp(320));
        b1.setGradientCenter(0.12f,0.06f);
        b1.setColors(dark?new int[]{0x66FF8833,0x00FF8833}:new int[]{0x80FFB37A,0x00FFB37A});
        GradientDrawable b2=new GradientDrawable(); b2.setShape(GradientDrawable.OVAL);
        b2.setGradientType(GradientDrawable.RADIAL_GRADIENT); b2.setGradientRadius(dp(360));
        b2.setGradientCenter(0.94f,0.55f);
        b2.setColors(dark?new int[]{0x554F6DF5,0x004F6DF5}:new int[]{0x739DB8FF,0x009DB8FF});
        GradientDrawable b3=new GradientDrawable(); b3.setShape(GradientDrawable.OVAL);
        b3.setGradientType(GradientDrawable.RADIAL_GRADIENT); b3.setGradientRadius(dp(300));
        b3.setGradientCenter(0.2f,0.97f);
        b3.setColors(dark?new int[]{0x449B5CF6,0x009B5CF6}:new int[]{0x66D9B8FF,0x00D9B8FF});
        return new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[]{base,b1,b2,b3});
    }
    // Prismal liquid-glass wrap with drawable fallback (netdisk-proven pattern).
    View glassWrap(View child,int radius){
        try{
            PrismalFrameLayout glass=new PrismalFrameLayout(this);
            child.setBackgroundColor(Color.TRANSPARENT);
            glass.addView(child,new FrameLayout.LayoutParams(-1,-2));
            PrismalLiquidGlass.applyBase(glass);
            glass.setCornerRadius(dp(radius));
            glass.setBlurRadius(3f);
            glass.setChromaticAberration(0.35f);
            glass.setGlassColor(dark?0x331C223A:0x33FFFFFF);
            glass.post(()->{try{glass.updateBackground();}catch(Throwable ignored){}});
            return glass;
        }catch(Throwable e){
            if(child.getParent()!=null)((ViewGroup)child.getParent()).removeView(child);
            child.setBackground(glassBg(radius));
            return child;
        }
    }
    TextView tv(String s,float size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(size);
        t.setTextColor(color); if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    LinearLayout.LayoutParams lp(int w,int h){ return new LinearLayout.LayoutParams(w,h); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("wol", MODE_PRIVATE);
        dark = (getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        FrameLayout frame=new FrameLayout(this);
        frame.setBackground(meshBg());
        ScrollView sv=new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20),dp(20),dp(20),dp(28));
        sv.addView(root);
        frame.addView(sv);
        // edge-to-edge insets
        frame.setOnApplyWindowInsetsListener((v,in)->{
            int top,bottom;
            if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets i=in.getInsets(WindowInsets.Type.systemBars());
                top=i.top; bottom=i.bottom;
            }else{ top=in.getSystemWindowInsetTop(); bottom=in.getSystemWindowInsetBottom(); }
            root.setPadding(dp(20),top+dp(16),dp(20),bottom+dp(28));
            return in;
        });

        // Header: brand + status chip
        LinearLayout header=new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleBox=new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(tv("虎啸唤醒",28,cText(),true));
        TextView sub=tv("远程唤醒 PC · 隧道优先",13,cMuted(),false);
        sub.setPadding(0,dp(2),0,0); titleBox.addView(sub);
        header.addView(titleBox,lp(0,-2));
        ((LinearLayout.LayoutParams)titleBox.getLayoutParams()).weight=1;
        TextView chip=tv("● 隧道",12,cAccent(),true);
        chip.setPadding(dp(12),dp(6),dp(12),dp(6));
        chip.setBackground(glassBg(999));
        header.addView(chip);
        root.addView(header);

        TextView hint=tv("远程：手机开 Tailscale → 子网路由访问 OpenWrt → 触发 WOL。局域网直发魔术包为备选。",
            13,cMuted(),false);
        hint.setPadding(0,dp(12),0,dp(16));
        root.addView(hint);

        // Glass form card
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(18),dp(14),dp(18),dp(18));
        etAddr = field(form, "OpenWrt 地址", sp.getString("addr",""), false);
        etUser = field(form, "OpenWrt 账号", sp.getString("user",""), false);
        etPass = field(form, "OpenWrt 密码（加密存本地）", decrypt(sp.getString("pass_enc","")), true);
        etMac  = field(form, "PC MAC", sp.getString("mac",""), false);
        etPcIp = field(form, "PC IP（可选，在线探测）", sp.getString("pcip",""), false);
        root.addView(glassWrap(form,28));

        // Hero button
        Button btnOne=btn("⚡ 一键唤醒 PC",true);
        LinearLayout.LayoutParams hlp=lp(-1,dp(60)); hlp.topMargin=dp(18);
        btnOne.setLayoutParams(hlp); btnOne.setTextSize(17);
        root.addView(btnOne);

        // 2x2 grid
        Button btnTun=btn("隧道唤醒",false);
        Button btnLan=btn("局域网直发",false);
        Button btnPing=btn("探测在线",false);
        Button btnSave=btn("保存配置",false);
        root.addView(gridRow(btnTun,btnLan));
        root.addView(gridRow(btnPing,btnSave));

        // Terminal log in glass
        LinearLayout logBox=new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        logBox.setPadding(dp(16),dp(12),dp(16),dp(14));
        logBox.addView(tv("日志",12,cMuted(),true));
        tvLog=new TextView(this);
        tvLog.setTextSize(12);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setTextColor(dark?0xFF7DE8A3:0xFF0B6B3A);
        tvLog.setPadding(0,dp(6),0,0);
        tvLog.setText("就绪。远程使用请先打开手机 Tailscale。");
        logBox.addView(tvLog);
        LinearLayout.LayoutParams llp=lp(-1,-2); llp.topMargin=dp(16);
        View logGlass=glassWrap(logBox,24); logGlass.setLayoutParams(llp);
        root.addView(logGlass);

        setContentView(frame);

        btnSave.setOnClickListener(v -> { save(); log("配置已保存，密码已加密存本地。"); });
        btnOne.setOnClickListener(v -> run(() -> { save(); wakeLan(); wakeTunnel(); probe(); }));
        btnTun.setOnClickListener(v -> run(() -> { save(); wakeTunnel(); probe(); }));
        btnLan.setOnClickListener(v -> run(() -> { save(); wakeLan(); probe(); }));
        btnPing.setOnClickListener(v -> run(this::probe));
    }

    LinearLayout gridRow(Button a,Button b){
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp=lp(-1,dp(50)); rlp.topMargin=dp(10);
        row.setLayoutParams(rlp);
        LinearLayout.LayoutParams alp=lp(0,-1); alp.weight=1; alp.rightMargin=dp(5);
        LinearLayout.LayoutParams blp=lp(0,-1); blp.weight=1; blp.leftMargin=dp(5);
        a.setLayoutParams(alp); b.setLayoutParams(blp);
        row.addView(a); row.addView(b);
        return row;
    }
    EditText field(LinearLayout p, String label, String val, boolean password) {
        TextView t=tv(label,12,cMuted(),true);
        t.setPadding(0,dp(10),0,dp(4)); p.addView(t);
        EditText e=new EditText(this);
        e.setText(val); e.setSingleLine(true);
        e.setTextSize(15); e.setTextColor(cText());
        e.setHintTextColor(cMuted());
        e.setBackground(glassBg(14));
        e.setPadding(dp(14),dp(10),dp(14),dp(10));
        if(password) e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        p.addView(e,lp(-1,-2));
        return e;
    }
    Button btn(String s, boolean primary) {
        Button b=new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary?Color.WHITE:cAccent());
        b.setBackground(primary?accentBg(18):glassBg(18));
        b.setStateListAnimator(null); b.setElevation(0); b.setTranslationZ(0);
        b.setIncludeFontPadding(false);
        return b;
    }
    void log(String s) { runOnUiThread(() -> tvLog.setText(tvLog.getText() + "\n" + s)); }
    interface Task { void go() throws Exception; }
    void run(Task t) {
        new Thread(() -> {
            try { t.go(); } catch (Exception e) { log("失败：" + e.getMessage()); }
        }).start();
    }
    void save() {
        sp.edit().putString("addr", etAddr.getText().toString().trim())
          .putString("user", etUser.getText().toString().trim())
          .putString("mac", etMac.getText().toString().trim())
          .putString("pcip", etPcIp.getText().toString().trim())
          .putString("pass_enc", encrypt(etPass.getText().toString())).apply();
    }

    // ---- LAN magic packet ----
    void wakeLan() {
        try {
            byte[] mac = parseMac(etMac.getText().toString());
            byte[] pkt = new byte[102];
            Arrays.fill(pkt, 0, 6, (byte)0xFF);
            for (int i=0;i<16;i++) System.arraycopy(mac,0,pkt,6+i*6,6);
            Set<String> targets = new LinkedHashSet<>(Arrays.asList("255.255.255.255"));
            try {
                Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
                while (nis.hasMoreElements()) {
                    for (InterfaceAddress ia : nis.nextElement().getInterfaceAddresses())
                        if (ia.getBroadcast()!=null) targets.add(ia.getBroadcast().getHostAddress());
                }
            } catch (Exception ignored) {}
            // subnet broadcast guess from OpenWrt addr
            String a = etAddr.getText().toString().trim();
            if (a.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) targets.add(a.substring(0,a.lastIndexOf('.'))+".255");
            DatagramSocket s = new DatagramSocket(); s.setBroadcast(true);
            for (String t : targets) for (int port : new int[]{9,7})
                for (int i=0;i<3;i++) s.send(new DatagramPacket(pkt,pkt.length,InetAddress.getByName(t),port));
            s.close();
            log("局域网魔术包已发 → " + targets);
        } catch (Exception e) { log("局域网直发失败：" + e.getMessage() + "（不在家时正常，靠隧道）"); }
    }

    // ---- Tunnel: Tailscale -> OpenWrt LuCI ----
    void wakeTunnel() throws Exception {
        String addr = etAddr.getText().toString().trim();
        String user = etUser.getText().toString().trim();
        String pass = etPass.getText().toString();
        String mac  = etMac.getText().toString().trim();
        if (pass.isEmpty()) { log("隧道唤醒需要 OpenWrt 密码，请填写后保存。"); return; }
        log("隧道模式：经 Tailscale 访问 http://" + addr + " …（连不上请确认手机 Tailscale 已开、子网路由已批准）");
        // 1) ubus session login + etherwake
        try {
            Resp login = http(addr, "/ubus", "POST",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"call\",\"params\":[\"00000000000000000000000000000000\",\"session\",\"login\",{\"username\":\""+esc(user)+"\",\"password\":\""+esc(pass)+"\"}]}",
                null, "application/json");
            Matcher m = Pattern.compile("\"ubus_rpc_session\"\\s*:\\s*\"([^\"]+)\"").matcher(login.body);
            if (m.find()) {
                String sess = m.group(1);
                log("OpenWrt 登录成功（ubus session）。");
                for (String iface : new String[]{"br-lan","lan"}) {
                    String r = http(addr, "/ubus", "POST",
                        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"call\",\"params\":[\""+sess+"\",\"file\",\"exec\",{\"command\":\"etherwake\",\"params\":[\"-i\",\""+iface+"\",\""+mac+"\"]}]}",
                        null, "application/json").body;
                    log("etherwake -i " + iface + " → " + trim(r));
                    if (r.contains("\"code\":0") || r.contains("\"code\": 0")) { log("隧道唤醒已触发 ✓"); return; }
                }
                log("ubus 执行未确认成功，改走 LuCI WOL 页面…");
            } else log("ubus 登录无 session，改走 LuCI 页面…");
        } catch (Exception e) { log("ubus 方式失败：" + e.getMessage() + "，改走 LuCI 页面…"); }

        // 2) LuCI form login + WOL page
        Resp login = http(addr, "/cgi-bin/luci/", "POST",
            "luci_username="+enc(user)+"&luci_password="+enc(pass), null, "application/x-www-form-urlencoded");
        String cookie = login.cookie;
        if (cookie == null) throw new Exception("LuCI 登录失败，未拿到 session cookie（检查密码/Tailscale）");
        log("LuCI 登录成功。");
        Resp page = http(addr, "/cgi-bin/luci/admin/network/wol", "GET", null, cookie, null);
        if (page.code == 403 || page.body.contains("luci_password")) throw new Exception("WOL 页面需重新登录或未装 luci-app-wol");
        String token = "";
        Matcher tm = Pattern.compile("name=\"token\"[^>]*value=\"([^\"]+)\"").matcher(page.body);
        if (tm.find()) token = tm.group(1);
        // common luci-app-wol fields; extra fields are ignored by LuCI
        String form = "token="+enc(token)
            + "&cbi.submit=1"
            + "&cbid.wol.1.mac="+enc(mac)
            + "&cbid.wol.1.iface=br-lan"
            + "&mac="+enc(mac) + "&iface=br-lan";
        Resp r = http(addr, "/cgi-bin/luci/admin/network/wol", "POST", form, cookie, "application/x-www-form-urlencoded");
        log("LuCI WOL 提交 → HTTP " + r.code + "。请看 PC 是否开机（表单字段因固件版本可能不同）。");
    }

    void probe() {
        String ip = etPcIp.getText().toString().trim();
        if (ip.isEmpty()) return;
        for (int i=0;i<6;i++) {
            try {
                if (InetAddress.getByName(ip).isReachable(2000)) { log("PC 在线 ✓ " + ip); return; }
                log("探测 PC " + ip + " …未响应("+(i+1)+"/6)");
                Thread.sleep(5000);
            } catch (Exception e) { log("探测失败：" + e.getMessage()); return; }
        }
        log("PC 暂未响应，可能还在开机或 IP 不对。");
    }

    static class Resp { int code; String body=""; String cookie; }
    Resp http(String addr, String path, String method, String body, String cookie, String ctype) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://"+addr+path).openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(8000);
        c.setRequestMethod(method); c.setInstanceFollowRedirects(false);
        if (cookie != null) c.setRequestProperty("Cookie", cookie);
        if (body != null) {
            c.setDoOutput(true);
            if (ctype != null) c.setRequestProperty("Content-Type", ctype);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        Resp r = new Resp(); r.code = c.getResponseCode();
        List<String> sc = c.getHeaderFields().get("Set-Cookie");
        if (sc != null) {
            StringBuilder sb = new StringBuilder();
            for (String s : sc) { if (sb.length()>0) sb.append("; "); sb.append(s.split(";")[0]); }
            r.cookie = sb.toString();
        }
        InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in != null) r.body = new String(readAll(in), StandardCharsets.UTF_8);
        return r;
    }
    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
        while ((n = in.read(buf)) > 0) o.write(buf,0,n);
        return o.toByteArray();
    }
    static byte[] parseMac(String mac) {
        String[] p = mac.trim().split("[:\\-]");
        if (p.length != 6) throw new IllegalArgumentException("MAC 格式不对");
        byte[] b = new byte[6];
        for (int i=0;i<6;i++) b[i] = (byte) Integer.parseInt(p[i],16);
        return b;
    }
    static String enc(String s) throws Exception { return URLEncoder.encode(s,"UTF-8"); }
    static String esc(String s) { return s.replace("\\","\\\\").replace("\"","\\\""); }
    static String trim(String s) { return s.length()>160 ? s.substring(0,160)+"…" : s; }

    // ---- Keystore AES-GCM password storage ----
    SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (ks.containsAlias("wolkey")) return ((KeyStore.SecretKeyEntry) ks.getEntry("wolkey",null)).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("wolkey", KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
    String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV(), ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(iv,0)+":"+Base64.encodeToString(ct,0);
        } catch (Exception e) { return ""; }
    }
    String decrypt(String enc) {
        if (enc == null || enc.isEmpty() || !enc.contains(":")) return "";
        try {
            String[] p = enc.split(":",2);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p[0],0)));
            return new String(c.doFinal(Base64.decode(p[1],0)), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }
}
