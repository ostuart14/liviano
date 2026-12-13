package cl.oscar.liviano;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Liviano: launcher mínimo con estilo iOS (modo oscuro), centrado en el audio Bluetooth.
 *
 * - Reloj grande tipo pantalla de bloqueo, logo propio opcional y estado de Bluetooth.
 * - Tarjeta "Reproduciendo" tipo vidrio: canción, artista, carátula, progreso y controles.
 * - Dock con 4 apps + todas las apps.
 *
 * Liviano de verdad: todo funciona por eventos. Lo único periódico es la barra de progreso
 * (1 vez por segundo) y solo mientras suena música y la pantalla de inicio está visible.
 */
public class MainActivity extends Activity {

    // Paleta modo oscuro de iOS
    private static final int BG = 0xFF000000;
    private static final int GLASS = 0x8C2C2C2E;        // gris translúcido
    private static final int GLASS_PRESSED = 0xB03A3A3C;
    private static final int GLASS_LINE = 0x14FFFFFF;   // borde fino
    private static final int CARD2 = 0xFF2C2C2E;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int TEXT2 = 0xFF98989F;
    private static final int BLUE = 0xFF0A84FF;
    private static final int GREEN = 0xFF30D158;
    private static final int ACCENT = 0xFF5E5CE6;       // color del brillo y la carátula vacía

    private static final int DOCK = 4;
    private static final int PICK_LOGO = 7;

    private SharedPreferences prefs;
    private PackageManager pm;
    private AudioManager audio;
    private MediaSessionManager msm;
    private ComponentName listenerCn;
    private MediaController controller;
    private boolean listening;
    private boolean receiverOn;
    private boolean visible;

    private TextView tvTitle, tvArtist, tvBtName, tvBtState, tvElapsed, tvRemaining;
    private ImageView ivArt, ivPlay, ivLogo;
    private View progressFill;
    private LinearLayout progressBox;
    private final ImageView[] dock = new ImageView[DOCK];

    // ---------- Ciclo de vida ----------

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("slots", MODE_PRIVATE);
        pm = getPackageManager();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
        listenerCn = new ComponentName(this, MediaListener.class);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        askBtPermission();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(btReceiver, f);
            receiverOn = true;
        } catch (Exception ignored) { }
        connectMedia();
        updateBt();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDock();
        connectMedia(); // por si recién se dio el permiso de música
        updateBt();
    }

    @Override
    protected void onStop() {
        super.onStop();
        visible = false;
        if (receiverOn) {
            try { unregisterReceiver(btReceiver); } catch (Exception ignored) { }
            receiverOn = false;
        }
        disconnectMedia();
        stopTicker();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        buildUi();
    }

    @Override
    public void onBackPressed() { /* pantalla de inicio: atrás no hace nada */ }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        updateBt();
    }

    // ---------- Interfaz ----------

    private void buildUi() {
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);

        // Brillo ambiente detrás de la música (un degradado radial: no gasta CPU)
        View glow = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setColors(new int[]{(ACCENT & 0x00FFFFFF) | 0x38000000, 0x00000000});
        g.setGradientRadius(dp(380));
        glow.setBackground(g);
        FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(dp(820), dp(640));
        gl.gravity = land ? (Gravity.TOP | Gravity.END) : (Gravity.CENTER);
        gl.topMargin = land ? -dp(200) : 0;
        gl.rightMargin = land ? -dp(120) : 0;
        frame.addView(glow, gl);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(22), dp(24), dp(18));

        View clock = buildClock(land);
        View now = buildNowPlaying(land);

        if (land) {
            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.addView(clock, new LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            np.leftMargin = dp(20);
            top.addView(now, np);
            root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            root.addView(clock, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            np.topMargin = dp(18);
            root.addView(now, np);
        }

        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(84));
        dl.topMargin = dp(16);
        dl.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(buildDock(), dl);

        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);

        loadLogo();
        updateMedia();
        updateBt();
        refreshDock();
    }

    /** Logo + fecha + hora tipo pantalla de bloqueo, y la pastilla de Bluetooth. */
    private View buildClock(boolean land) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(0, land ? 0 : dp(8), 0, 0);

        ivLogo = new ImageView(this);
        ivLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams lg = new LinearLayout.LayoutParams(dp(150), dp(46));
        lg.bottomMargin = dp(16);
        box.addView(ivLogo, lg);

        TextClock date = new TextClock(this);
        date.setFormat24Hour("EEEE, d 'de' MMMM");
        date.setFormat12Hour("EEEE, d 'de' MMMM");
        date.setTextColor(0xCCEBEBF5);
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        date.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        box.addView(date);

        TextClock time = new TextClock(this);
        time.setFormat24Hour("H:mm");
        time.setFormat12Hour("H:mm");
        time.setTextColor(TEXT);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, land ? 104 : 88);
        time.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        time.setLetterSpacing(-0.05f);
        time.setIncludeFontPadding(false);
        box.addView(time);

        // Pastilla de Bluetooth: círculo azul + nombre + estado
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(8), 0, dp(20), 0);
        pill.setBackground(glass(dp(26), true));

        FrameLayout dot = new FrameLayout(this);
        dot.setBackground(rounded(BLUE, dp(18)));
        ImageView bt = new ImageView(this);
        bt.setImageResource(R.drawable.ic_bt);
        bt.setColorFilter(TEXT);
        FrameLayout.LayoutParams btl = new FrameLayout.LayoutParams(dp(18), dp(18));
        btl.gravity = Gravity.CENTER;
        dot.addView(bt, btl);
        pill.addView(dot, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout lines = new LinearLayout(this);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(dp(10), 0, 0, 0);
        tvBtName = text(15, TEXT, true);
        tvBtName.setSingleLine(true);
        tvBtName.setEllipsize(TextUtils.TruncateAt.END);
        tvBtName.setMaxWidth(dp(190));
        tvBtState = text(12, TEXT2, true);
        lines.addView(tvBtName);
        lines.addView(tvBtState);
        pill.addView(lines);

        pill.setOnClickListener(v -> openBluetooth());
        pill.setOnLongClickListener(v -> {
            showPicker("bt", "App para conectar el Bluetooth");
            return true;
        });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
        pl.topMargin = dp(22);
        box.addView(pill, pl);

        box.setOnLongClickListener(v -> { showClockMenu(); return true; });
        return box;
    }

    /** Tarjeta tipo vidrio "Reproduciendo". */
    private View buildNowPlaying(boolean land) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(26), dp(26), dp(26), dp(26));
        card.setBackground(glass(dp(30), true));
        card.setOnClickListener(v -> openMusic());
        card.setOnLongClickListener(v -> {
            showPicker("music", "Elige tu app de música Bluetooth");
            return true;
        });

        ivArt = new ImageView(this);
        GradientDrawable artBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{ACCENT, 0xFF1C1C1E});
        artBg.setCornerRadius(dp(18));
        ivArt.setBackground(artBg);
        ivArt.setClipToOutline(true);
        ivArt.setElevation(dp(12));
        int art = land ? dp(200) : dp(220);
        card.addView(ivArt, new LinearLayout.LayoutParams(art, art));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);

        // "AUDIO BLUETOOTH" con ícono
        LinearLayout src = new LinearLayout(this);
        src.setOrientation(LinearLayout.HORIZONTAL);
        src.setGravity(Gravity.CENTER_VERTICAL | (land ? Gravity.START : Gravity.CENTER_HORIZONTAL));
        ImageView sIc = new ImageView(this);
        sIc.setImageResource(R.drawable.ic_bt);
        sIc.setColorFilter(TEXT2);
        src.addView(sIc, new LinearLayout.LayoutParams(dp(14), dp(14)));
        TextView sTx = text(13, TEXT2, true);
        sTx.setText("AUDIO BLUETOOTH");
        sTx.setLetterSpacing(0.05f);
        sTx.setPadding(dp(6), 0, 0, 0);
        src.addView(sTx);
        info.addView(src, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvTitle = text(30, TEXT, true);
        tvTitle.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        tvTitle.setLetterSpacing(-0.02f);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setPadding(0, dp(8), 0, 0);
        info.addView(tvTitle);

        tvArtist = text(19, TEXT2, false);
        tvArtist.setMaxLines(2);
        tvArtist.setEllipsize(TextUtils.TruncateAt.END);
        tvArtist.setPadding(0, dp(2), 0, 0);
        info.addView(tvArtist);

        if (!land) {
            tvTitle.setGravity(Gravity.CENTER);
            tvArtist.setGravity(Gravity.CENTER);
        }

        // Barra de progreso + tiempos
        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(rounded(0x24FFFFFF, dp(3)));
        progressFill = new View(this);
        progressFill.setBackground(rounded(0xD9FFFFFF, dp(3)));
        track.addView(progressFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        progressBox.addView(track, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));
        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tvElapsed = text(12, TEXT2, true);
        tvRemaining = text(12, TEXT2, true);
        tvRemaining.setGravity(Gravity.END);
        times.addView(tvElapsed, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(tvRemaining, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = dp(6);
        progressBox.addView(times, tl);
        LinearLayout.LayoutParams pbl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbl.topMargin = dp(22);
        info.addView(progressBox, pbl);

        // Controles
        LinearLayout ctr = new LinearLayout(this);
        ctr.setOrientation(LinearLayout.HORIZONTAL);
        ctr.setGravity(Gravity.CENTER);
        ctr.addView(control(R.drawable.ic_prev, KeyEvent.KEYCODE_MEDIA_PREVIOUS, false),
                new LinearLayout.LayoutParams(dp(60), dp(60)));
        ivPlay = control(R.drawable.ic_play, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(76), dp(76));
        pp.leftMargin = dp(30);
        pp.rightMargin = dp(30);
        ctr.addView(ivPlay, pp);
        ctr.addView(control(R.drawable.ic_next, KeyEvent.KEYCODE_MEDIA_NEXT, false),
                new LinearLayout.LayoutParams(dp(60), dp(60)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.topMargin = dp(12);
        info.addView(ctr, cl);

        LinearLayout.LayoutParams il;
        if (land) {
            il = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            il.leftMargin = dp(26);
        } else {
            il = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            il.topMargin = dp(20);
        }
        card.addView(info, il);
        return card;
    }

    private ImageView control(int icon, final int keycode, boolean main) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (main) {
            b.setBackground(pressable(TEXT, 0xFFD1D1D6, dp(38)));
            b.setColorFilter(Color.BLACK);
            b.setElevation(dp(8));
            b.setPadding(dp(21), dp(21), dp(21), dp(21));
        } else {
            b.setBackground(pressable(Color.TRANSPARENT, 0x33FFFFFF, dp(30)));
            b.setColorFilter(TEXT);
            b.setPadding(dp(13), dp(13), dp(13), dp(13));
        }
        b.setOnClickListener(v -> media(keycode));
        return b;
    }

    /** Dock tipo iPhone: 4 apps + separador + todas las apps. */
    private View buildDock() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), 0, dp(14), 0);
        bar.setBackground(glass(dp(30), false));

        for (int i = 0; i < DOCK; i++) {
            final String key = "dock" + i;
            ImageView ic = squircle();
            ic.setOnClickListener(v -> {
                ComponentName cn = getSlot(key);
                if (cn != null) launch(cn);
                else showPicker(key, "Elige una app para el dock");
            });
            ic.setOnLongClickListener(v -> {
                showPicker(key, "Elige una app para el dock");
                return true;
            });
            dock[i] = ic;
            bar.addView(ic, dockParams());
        }

        View sep = new View(this);
        sep.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(dp(1), dp(40));
        sl.leftMargin = dp(8);
        sl.rightMargin = dp(8);
        bar.addView(sep, sl);

        ImageView all = squircle();
        all.setBackground(rounded(0x1FFFFFFF, dp(15)));
        all.setImageResource(R.drawable.ic_apps);
        all.setColorFilter(TEXT);
        all.setPadding(dp(18), dp(18), dp(18), dp(18));
        all.setOnClickListener(v -> showPicker(null, "Todas las apps"));
        bar.addView(all, dockParams());
        return bar;
    }

    private ImageView squircle() {
        ImageView ic = new ImageView(this);
        ic.setBackground(rounded(0x14FFFFFF, dp(15)));
        ic.setClipToOutline(true);
        ic.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ic.setOnTouchListener(dim);
        return ic;
    }

    private LinearLayout.LayoutParams dockParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(60), dp(60));
        lp.leftMargin = dp(8);
        lp.rightMargin = dp(8);
        return lp;
    }

    /** Oscurece el ícono al tocarlo, como en iOS. */
    private final View.OnTouchListener dim = (v, e) -> {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) v.setAlpha(0.55f);
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) v.setAlpha(1f);
        return false;
    };

    private void refreshDock() {
        for (int i = 0; i < DOCK; i++) {
            ImageView ic = dock[i];
            if (ic == null) continue;
            ActivityInfo ai = activityFor("dock" + i);
            if (ai != null) {
                ic.clearColorFilter();
                ic.setPadding(0, 0, 0, 0);
                ic.setImageDrawable(ai.loadIcon(pm));
            } else {
                ic.setImageResource(R.drawable.ic_plus);
                ic.setColorFilter(TEXT2);
                ic.setPadding(dp(19), dp(19), dp(19), dp(19));
            }
        }
    }

    // ---------- Menú del reloj y logo ----------

    private void showClockMenu() {
        boolean has = prefs.getString("logo", null) != null;
        String[] items = has
                ? new String[]{"Ajustes del sistema", "Cambiar logo", "Quitar logo"}
                : new String[]{"Ajustes del sistema", "Poner logo"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    if (w == 0) open(new Intent(Settings.ACTION_SETTINGS));
                    else if (w == 1) pickLogo();
                    else { prefs.edit().remove("logo").apply(); loadLogo(); }
                })
                .show();
    }

    private void pickLogo() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("image/*");
        try {
            startActivityForResult(it, PICK_LOGO);
        } catch (Exception e) {
            Toast.makeText(this, "No hay explorador de archivos", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_LOGO || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { }
        prefs.edit().putString("logo", u.toString()).apply();
        loadLogo();
    }

    /** Carga el logo reducido a su tamaño en pantalla para no gastar RAM. */
    private void loadLogo() {
        if (ivLogo == null) return;
        String s = prefs.getString("logo", null);
        Bitmap bm = null;
        if (s != null) {
            Uri u = Uri.parse(s);
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                InputStream in = getContentResolver().openInputStream(u);
                BitmapFactory.decodeStream(in, null, o);
                if (in != null) in.close();
                int sample = 1;
                int maxW = dp(150) * 2;
                while (o.outWidth / (sample * 2) >= maxW) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                in = getContentResolver().openInputStream(u);
                bm = BitmapFactory.decodeStream(in, null, o2);
                if (in != null) in.close();
            } catch (Exception ignored) { }
        }
        ivLogo.setImageBitmap(bm);
        ivLogo.setVisibility(bm != null ? View.VISIBLE : View.GONE);
    }

    // ---------- Música (incluye audio Bluetooth) ----------

    private final MediaSessionManager.OnActiveSessionsChangedListener sessions =
            list -> pickController(list);

    private final MediaController.Callback mediaCb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { updateMedia(); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { updateMedia(); }
        @Override public void onSessionDestroyed() {
            try {
                pickController(listening ? msm.getActiveSessions(listenerCn) : null);
            } catch (Exception e) {
                setController(null);
            }
        }
    };

    private void connectMedia() {
        if (listening) return;
        if (msm == null || !hasMusicAccess()) {
            updateMedia();
            return;
        }
        try {
            msm.addOnActiveSessionsChangedListener(sessions, listenerCn);
            listening = true;
            pickController(msm.getActiveSessions(listenerCn));
        } catch (SecurityException e) {
            listening = false;
            updateMedia();
        }
    }

    private void disconnectMedia() {
        if (listening) {
            try { msm.removeOnActiveSessionsChangedListener(sessions); } catch (Exception ignored) { }
            listening = false;
        }
        setController(null);
    }

    /** Prefiere lo que está sonando; si nada suena, la última fuente activa. */
    private void pickController(List<MediaController> list) {
        MediaController best = null;
        if (list != null) {
            for (MediaController c : list) {
                if (getPackageName().equals(c.getPackageName())) continue;
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { best = c; break; }
                if (best == null) best = c;
            }
        }
        setController(best);
    }

    private void setController(MediaController c) {
        if (controller != null) {
            try { controller.unregisterCallback(mediaCb); } catch (Exception ignored) { }
        }
        controller = c;
        if (c != null) c.registerCallback(mediaCb);
        updateMedia();
    }

    private boolean isPlaying() {
        if (controller == null) return false;
        PlaybackState s = controller.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    private void updateMedia() {
        if (tvTitle == null) return;
        MediaMetadata md = controller != null ? controller.getMetadata() : null;
        String title = null, artist = null;
        Bitmap art = null;
        if (md != null) {
            title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
            artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(artist)) artist = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            String album = md.getString(MediaMetadata.METADATA_KEY_ALBUM);
            if (!TextUtils.isEmpty(artist) && !TextUtils.isEmpty(album)) artist = artist + " · " + album;
            art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        }

        if (controller == null) {
            tvTitle.setText("Sin reproducción");
            tvArtist.setText(hasMusicAccess()
                    ? "Conecta tu teléfono y dale play"
                    : "Toca aquí para ver la canción que suena");
        } else {
            tvTitle.setText(TextUtils.isEmpty(title) ? "Reproduciendo" : title);
            tvArtist.setText(artist == null ? "" : artist);
        }

        if (art != null) {
            ivArt.clearColorFilter();
            ivArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
            ivArt.setPadding(0, 0, 0, 0);
            ivArt.setImageBitmap(art);
        } else {
            ivArt.setImageResource(R.drawable.ic_music);
            ivArt.setColorFilter(0xBFFFFFFF);
            ivArt.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int p = dp(66);
            ivArt.setPadding(p, p, p, p);
        }
        boolean playing = isPlaying();
        ivPlay.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);

        updateProgress();
        if (playing && visible) startTicker(); else stopTicker();
    }

    // Barra de progreso: se actualiza 1 vez por segundo solo mientras suena
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateProgress();
            if (progressBox != null) progressBox.postDelayed(this, 1000);
        }
    };

    private void startTicker() {
        if (progressBox == null) return;
        progressBox.removeCallbacks(ticker);
        progressBox.postDelayed(ticker, 1000);
    }

    private void stopTicker() {
        if (progressBox != null) progressBox.removeCallbacks(ticker);
    }

    private void updateProgress() {
        if (progressBox == null) return;
        long dur = 0, pos = 0;
        if (controller != null) {
            MediaMetadata md = controller.getMetadata();
            PlaybackState st = controller.getPlaybackState();
            if (md != null) dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (st != null) {
                pos = st.getPosition();
                if (st.getState() == PlaybackState.STATE_PLAYING) {
                    pos += (long) ((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime())
                            * st.getPlaybackSpeed());
                }
            }
        }
        if (dur <= 0) { // la fuente no informa duración: ocultamos la barra
            progressBox.setVisibility(View.INVISIBLE);
            return;
        }
        progressBox.setVisibility(View.VISIBLE);
        pos = Math.max(0, Math.min(pos, dur));
        View track = (View) progressFill.getParent();
        int w = track.getWidth();
        if (w > 0) {
            ViewGroup.LayoutParams lp = progressFill.getLayoutParams();
            lp.width = (int) (w * pos / dur);
            progressFill.setLayoutParams(lp);
        } else {
            track.post(this::updateProgress); // aún no se mide
        }
        tvElapsed.setText(fmt(pos));
        tvRemaining.setText("-" + fmt(dur - pos));
    }

    private static String fmt(long ms) {
        long s = ms / 1000;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    /** Controles: usa la sesión de música; si no hay permiso, manda teclas multimedia. */
    private void media(int keycode) {
        if (controller != null) {
            MediaController.TransportControls tc = controller.getTransportControls();
            if (keycode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                if (isPlaying()) tc.pause(); else tc.play();
            } else if (keycode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                tc.skipToNext();
            } else {
                tc.skipToPrevious();
            }
            return;
        }
        long t = SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, keycode, 0));
        audio.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, keycode, 0));
    }

    private void openMusic() {
        if (!hasMusicAccess()) {
            Toast.makeText(this, "Activa \"Liviano\" en la lista para ver la canción",
                    Toast.LENGTH_LONG).show();
            open(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            return;
        }
        ComponentName cn = getSlot("music");
        if (cn != null) { launch(cn); return; }
        if (controller != null) {
            Intent it = pm.getLaunchIntentForPackage(controller.getPackageName());
            if (it != null) { open(it); return; }
        }
        showPicker("music", "Elige tu app de música Bluetooth");
    }

    private boolean hasMusicAccess() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(getPackageName());
    }

    // ---------- Bluetooth ----------

    private final Runnable btUpdate = this::updateBt;

    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (tvBtName == null) return;
            tvBtName.removeCallbacks(btUpdate);
            tvBtName.postDelayed(btUpdate, 600); // da tiempo a que llegue el nombre del teléfono
        }
    };

    private void askBtPermission() {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission("android.permission.BLUETOOTH_CONNECT")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 1);
        }
    }

    private boolean hasBtPermission() {
        return Build.VERSION.SDK_INT < 31
                || checkSelfPermission("android.permission.BLUETOOTH_CONNECT")
                == PackageManager.PERMISSION_GRANTED;
    }

    private void updateBt() {
        if (tvBtName == null) return;
        String name = null;
        boolean enabled = false;
        if (hasBtPermission()) {
            try {
                BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
                if (a != null && a.isEnabled()) {
                    enabled = true;
                    Set<BluetoothDevice> set = a.getBondedDevices();
                    if (set != null) {
                        for (BluetoothDevice d : set) {
                            if (isConnected(d)) { name = d.getName(); break; }
                        }
                    }
                }
            } catch (Exception ignored) { }
        }
        if (name != null) {
            tvBtName.setText(name);
            tvBtState.setText("Conectado");
            tvBtState.setTextColor(GREEN);
        } else if (enabled) {
            tvBtName.setText("Bluetooth");
            tvBtState.setText("Sin teléfono conectado");
            tvBtState.setTextColor(TEXT2);
        } else {
            // En algunas radios el Bluetooth es un chip aparte que Android no ve.
            tvBtName.setText("Bluetooth");
            tvBtState.setText("Toca para conectar");
            tvBtState.setTextColor(TEXT2);
        }
    }

    private static boolean isConnected(BluetoothDevice d) {
        try {
            Method m = d.getClass().getMethod("isConnected");
            Object r = m.invoke(d);
            return r instanceof Boolean && (Boolean) r;
        } catch (Exception e) {
            return false;
        }
    }

    private void openBluetooth() {
        ComponentName cn = getSlot("bt");
        if (cn != null) { launch(cn); return; }
        open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
    }

    // ---------- Abrir apps ----------

    private void launch(ComponentName cn) {
        Intent it = new Intent(Intent.ACTION_MAIN);
        it.addCategory(Intent.CATEGORY_LAUNCHER);
        it.setComponent(cn);
        it.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        open(it);
    }

    private void open(Intent it) {
        try {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            overridePendingTransition(0, 0); // sin animación
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir", Toast.LENGTH_SHORT).show();
        }
    }

    /** key != null: asignar app a ese espacio. key == null: abrir cualquier app. */
    private void showPicker(final String key, String title) {
        final List<App> apps = loadApps();
        if (key != null) apps.add(0, null);

        AlertDialog.Builder b = new AlertDialog.Builder(this,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        b.setTitle(title);
        b.setAdapter(new AppAdapter(apps), (dialog, which) -> {
            App a = apps.get(which);
            if (key == null) {
                if (a != null) launch(a.cn);
                return;
            }
            if (a == null) prefs.edit().remove(key).apply();
            else prefs.edit().putString(key, a.cn.flattenToString()).apply();
            refreshDock();
        });
        b.setNegativeButton("Cerrar", null);
        b.show();
    }

    // ---------- Datos ----------

    private ComponentName getSlot(String key) {
        String s = prefs.getString(key, null);
        return s == null ? null : ComponentName.unflattenFromString(s);
    }

    private ActivityInfo activityFor(String key) {
        ComponentName cn = getSlot(key);
        if (cn == null) return null;
        try {
            return pm.getActivityInfo(cn, 0);
        } catch (PackageManager.NameNotFoundException e) {
            prefs.edit().remove(key).apply(); // la app se desinstaló
            return null;
        }
    }

    private static class App {
        final ComponentName cn;
        final String label;
        final ResolveInfo ri;
        App(ComponentName cn, String label, ResolveInfo ri) {
            this.cn = cn; this.label = label; this.ri = ri;
        }
    }

    private List<App> loadApps() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
        List<App> out = new ArrayList<>(list.size());
        String me = getPackageName();
        for (ResolveInfo ri : list) {
            if (me.equals(ri.activityInfo.packageName)) continue;
            out.add(new App(
                    new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name),
                    String.valueOf(ri.loadLabel(pm)), ri));
        }
        final Collator col = Collator.getInstance();
        Collections.sort(out, new Comparator<App>() {
            @Override public int compare(App a, App b) { return col.compare(a.label, b.label); }
        });
        return out;
    }

    private class AppAdapter extends BaseAdapter {
        private final List<App> apps;
        AppAdapter(List<App> apps) { this.apps = apps; }

        @Override public int getCount() { return apps.size(); }
        @Override public Object getItem(int pos) { return apps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            LinearLayout row;
            if (convert instanceof LinearLayout) {
                row = (LinearLayout) convert;
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(16), dp(10), dp(16), dp(10));
                ImageView iv = new ImageView(MainActivity.this);
                iv.setBackground(rounded(CARD2, dp(10)));
                iv.setClipToOutline(true);
                row.addView(iv, new LinearLayout.LayoutParams(dp(42), dp(42)));
                TextView tv = new TextView(MainActivity.this);
                tv.setTextColor(TEXT);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                tv.setPadding(dp(16), 0, 0, 0);
                row.addView(tv);
            }
            ImageView iv = (ImageView) row.getChildAt(0);
            TextView tv = (TextView) row.getChildAt(1);
            App a = apps.get(pos);
            if (a == null) {
                iv.setImageDrawable(null);
                tv.setText("— Dejar vacío / por defecto —");
            } else {
                iv.setImageDrawable(a.ri.loadIcon(pm)); // se carga solo al mostrarse
                tv.setText(a.label);
            }
            return row;
        }
    }

    // ---------- Utilidades ----------

    private TextView text(int sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Panel tipo vidrio: gris translúcido con borde fino. */
    private StateListDrawable glass(int radius, boolean pressFeedback) {
        StateListDrawable s = new StateListDrawable();
        if (pressFeedback) {
            s.addState(new int[]{android.R.attr.state_pressed}, glassShape(GLASS_PRESSED, radius));
            s.addState(new int[]{android.R.attr.state_focused}, glassShape(GLASS_PRESSED, radius));
        }
        s.addState(new int[]{}, glassShape(GLASS, radius));
        return s;
    }

    private GradientDrawable glassShape(int color, int radius) {
        GradientDrawable g = rounded(color, radius);
        g.setStroke(Math.max(1, dp(1)), GLASS_LINE);
        return g;
    }

    private static StateListDrawable pressable(int normal, int pressed, int radius) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, rounded(pressed, radius));
        s.addState(new int[]{android.R.attr.state_focused}, rounded(pressed, radius));
        s.addState(new int[]{}, rounded(normal, radius));
        return s;
    }

    private static GradientDrawable rounded(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
