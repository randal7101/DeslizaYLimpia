package com.deslizaylimpia;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Desliza y Limpia: revisa el carrete foto por foto.
 * Izquierda = borrar, derecha = conservar, arriba = mover a un álbum.
 * Nada se borra hasta que tocas "Aplicar": entonces Android pide una sola confirmación
 * y las fotos van a la papelera del sistema (se pueden recuperar durante 30 días).
 */
public class MainActivity extends Activity {

    // ---------- Datos ----------
    static class Item {
        long id;
        boolean video;
        long fecha;      // milisegundos
        long tam;        // bytes
        String album = "";
        String nombre = "";
        String mime = "";
        String ruta = "";  // RELATIVE_PATH, ej. "DCIM/Camera/"
        long duracion;
        Uri uri;
    }

    static class Decision {
        int pos;
        int tipo; // 0 conservar, 1 borrar, 2 mover
        Decision(int pos, int tipo) { this.pos = pos; this.tipo = tipo; }
    }

    static final int REQ_PERMISOS = 1, REQ_TRASH = 2, REQ_WRITE = 3;
    static final int CONSERVAR = 0, BORRAR = 1, MOVER = 2;

    final List<Item> todos = new ArrayList<>();
    List<Item> lista = new ArrayList<>();
    int pos = 0;
    final ArrayList<Decision> historial = new ArrayList<>();
    final LinkedHashMap<Long, Item> paraBorrar = new LinkedHashMap<>();
    final LinkedHashMap<Long, String> paraMover = new LinkedHashMap<>();   // id -> ruta destino
    final Map<Long, Item> porId = new HashMap<>();
    final Set<Long> revisados = new HashSet<>();
    final Map<String, String> rutaDeAlbum = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    final ExecutorService hilos = Executors.newFixedThreadPool(2);
    final Handler ui = new Handler(Looper.getMainLooper());
    LruCache<Long, Bitmap> cache;
    SharedPreferences prefs;
    boolean borrarDefinitivo = false;
    int vistos = 0;

    // ---------- Vistas del modo deslizar ----------
    FrameLayout tarjeta;
    ImageView imagen;
    TextView play, etiquetaBorrar, etiquetaConservar, etiquetaMover, info, contador, pendientes;
    float dp;
    int anchoPantalla, altoPantalla;

    // =====================================================================
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        anchoPantalla = dm.widthPixels;
        altoPantalla = dm.heightPixels;
        int mem = (int) (Runtime.getRuntime().maxMemory() / 1024);
        cache = new LruCache<Long, Bitmap>(mem / 5) {
            @Override protected int sizeOf(Long k, Bitmap v) { return v.getAllocationByteCount() / 1024; }
        };
        prefs = getSharedPreferences("estado", MODE_PRIVATE);
        borrarDefinitivo = prefs.getBoolean("definitivo", false);
        getWindow().setStatusBarColor(0xFF111118);
        getWindow().setNavigationBarColor(0xFF111118);
        if (tienePermiso()) cargarTodo(); else pantallaPermiso();
    }

    // ---------- Permisos ----------
    String[] permisosNecesarios() {
        if (Build.VERSION.SDK_INT >= 34)
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= 33)
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    boolean tienePermiso() {
        if (Build.VERSION.SDK_INT >= 33)
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                    || (Build.VERSION.SDK_INT >= 34 && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED);
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    boolean accesoParcial() {
        return Build.VERSION.SDK_INT >= 34
                && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED;
    }

    void pantallaPermiso() {
        LinearLayout l = columna();
        l.setGravity(Gravity.CENTER);
        l.setPadding(px(32), px(32), px(32), px(32));
        l.addView(texto("🗂️", 64, Color.WHITE, true));
        l.addView(texto("Desliza y Limpia", 28, Color.WHITE, true));
        TextView t = texto("Para revisar tus fotos y videos, la app necesita permiso para verlos.\n\n" +
                "Nada se borra sin que tú lo confirmes, y lo borrado va a la papelera del teléfono durante 30 días.", 16, 0xFFBBBBCC, false);
        t.setPadding(0, px(16), 0, px(24));
        l.addView(t);
        Button b = boton("Dar permiso", 0xFF4F7CFF);
        b.setOnClickListener(v -> requestPermissions(permisosNecesarios(), REQ_PERMISOS));
        l.addView(b);
        setContentView(l);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] permisos, int[] resultados) {
        super.onRequestPermissionsResult(req, permisos, resultados);
        if (req != REQ_PERMISOS) return;
        if (tienePermiso()) cargarTodo();
        else Toast.makeText(this, "Sin permiso no puedo ver tus fotos. Puedes darlo en Ajustes > Apps > Desliza y Limpia > Permisos.", Toast.LENGTH_LONG).show();
    }

    // ---------- Cargar carrete ----------
    void cargarTodo() {
        LinearLayout l = columna();
        l.setGravity(Gravity.CENTER);
        l.addView(texto("Leyendo tu carrete…", 18, Color.WHITE, false));
        setContentView(l);
        hilos.execute(() -> {
            List<Item> res = consultar();
            ui.post(() -> {
                todos.clear(); todos.addAll(res);
                porId.clear(); rutaDeAlbum.clear();
                for (Item it : todos) {
                    porId.put(it.id, it);
                    if (it.album != null && it.album.length() > 0 && it.ruta != null && it.ruta.length() > 0 && !rutaDeAlbum.containsKey(it.album))
                        rutaDeAlbum.put(it.album, it.ruta);
                }
                cargarRevisados();
                restaurarPendientes();
                pantallaInicio();
            });
        });
    }

    List<Item> consultar() {
        List<Item> res = new ArrayList<>();
        ContentResolver cr = getContentResolver();
        Uri coleccion = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String[] proy = {
                MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DURATION
        };
        String sel = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN (" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + "," + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")";
        try (Cursor c = cr.query(coleccion, proy, sel, null, null)) {
            if (c == null) return res;
            int iId = c.getColumnIndexOrThrow(proy[0]), iTipo = c.getColumnIndexOrThrow(proy[1]), iTomada = c.getColumnIndexOrThrow(proy[2]),
                    iAgregada = c.getColumnIndexOrThrow(proy[3]), iTam = c.getColumnIndexOrThrow(proy[4]), iAlbum = c.getColumnIndexOrThrow(proy[5]),
                    iNombre = c.getColumnIndexOrThrow(proy[6]), iMime = c.getColumnIndexOrThrow(proy[7]), iRuta = c.getColumnIndexOrThrow(proy[8]),
                    iDur = c.getColumnIndexOrThrow(proy[9]);
            while (c.moveToNext()) {
                Item it = new Item();
                it.id = c.getLong(iId);
                it.video = c.getInt(iTipo) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
                long tomada = c.isNull(iTomada) ? 0 : c.getLong(iTomada);
                it.fecha = tomada > 0 ? tomada : c.getLong(iAgregada) * 1000L;
                it.tam = c.getLong(iTam);
                it.album = c.isNull(iAlbum) ? "" : c.getString(iAlbum);
                it.nombre = c.isNull(iNombre) ? "" : c.getString(iNombre);
                it.mime = c.isNull(iMime) ? "" : c.getString(iMime);
                it.ruta = c.isNull(iRuta) ? "" : c.getString(iRuta);
                it.duracion = c.isNull(iDur) ? 0 : c.getLong(iDur);
                it.uri = ContentUris.withAppendedId(it.video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.id);
                res.add(it);
            }
        } catch (Exception e) {
            // si algo falla, se devuelve lo que se haya leído
        }
        Collections.sort(res, (a, b) -> Long.compare(b.fecha, a.fecha)); // orden del carrete: más recientes primero
        return res;
    }

    // ---------- Pantalla de inicio ----------
    void pantallaInicio() {
        pantallaActualEsFinal = false; tarjeta = null; contador = null;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF111118);
        LinearLayout l = columna();
        l.setPadding(px(24), px(28), px(24), px(28));
        sv.addView(l);

        int fotos = 0, videos = 0, yaRev = 0;
        for (Item it : todos) { if (it.video) videos++; else fotos++; if (revisados.contains(it.id)) yaRev++; }
        l.addView(texto("Desliza y Limpia", 30, Color.WHITE, true));
        TextView resumen = texto(fmt(fotos) + " fotos y " + fmt(videos) + " videos en tu teléfono" +
                (yaRev > 0 ? "\nYa revisaste " + fmt(yaRev) : ""), 15, 0xFFAAAACC, false);
        resumen.setPadding(0, px(4), 0, px(16));
        l.addView(resumen);

        if (accesoParcial()) {
            TextView aviso = texto("⚠️ Solo diste acceso a algunas fotos. Para revisar todo el carrete, toca aquí y elige \"Permitir todo\".", 14, 0xFFFFCC66, false);
            aviso.setPadding(0, 0, 0, px(14));
            aviso.setOnClickListener(v -> requestPermissions(permisosNecesarios(), REQ_PERMISOS));
            l.addView(aviso);
        }

        // Cómo funciona
        LinearLayout ayuda = columna();
        ayuda.setPadding(px(16), px(14), px(16), px(14));
        ayuda.setBackground(fondo(0xFF1D1D2B, 16));
        ayuda.addView(texto("⬅️  Desliza a la izquierda: BORRAR", 15, 0xFFFF7A7A, false));
        ayuda.addView(texto("➡️  Desliza a la derecha: CONSERVAR", 15, 0xFF6EE7A0, false));
        ayuda.addView(texto("⬆️  Desliza hacia arriba: MOVER a un álbum", 15, 0xFF7AB8FF, false));
        ayuda.addView(texto("↩️  Deshacer si te equivocas", 15, 0xFFDDDDEE, false));
        TextView nota = texto("Nada se borra hasta que tocas \"Aplicar\".", 13, 0xFF9999AA, false);
        nota.setPadding(0, px(6), 0, 0);
        ayuda.addView(nota);
        l.addView(ayuda);

        l.addView(subtitulo("¿Qué quieres revisar?"));
        RadioGroup tipo = new RadioGroup(this);
        RadioButton rTodo = radio("Fotos y videos"), rFotos = radio("Solo fotos"), rVideos = radio("Solo videos");
        tipo.addView(rTodo); tipo.addView(rFotos); tipo.addView(rVideos);
        int tipoGuardado = prefs.getInt("tipo", 0);
        (tipoGuardado == 1 ? rFotos : tipoGuardado == 2 ? rVideos : rTodo).setChecked(true);
        l.addView(tipo);

        l.addView(subtitulo("Álbum"));
        List<String> albumes = new ArrayList<>();
        albumes.add("Todos los álbumes");
        Map<String, Integer> conteo = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Item it : todos) { String a = it.album.length() > 0 ? it.album : "(sin álbum)"; Integer n = conteo.get(a); conteo.put(a, n == null ? 1 : n + 1); }
        List<String> nombresAlbum = new ArrayList<>(conteo.keySet());
        for (String a : nombresAlbum) albumes.add(a + "  (" + fmt(conteo.get(a)) + ")");
        Spinner spAlbum = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, albumes);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spAlbum.setAdapter(ad);
        spAlbum.setBackground(fondo(0xFF2A2A3A, 12));
        spAlbum.setPadding(px(12), px(10), px(12), px(10));
        l.addView(spAlbum);

        l.addView(subtitulo("Orden"));
        RadioGroup orden = new RadioGroup(this);
        RadioButton rRecientes = radio("Más recientes primero (como el carrete)"), rAntiguas = radio("Más antiguas primero");
        orden.addView(rRecientes); orden.addView(rAntiguas);
        (prefs.getBoolean("antiguas", false) ? rAntiguas : rRecientes).setChecked(true);
        l.addView(orden);

        CheckBox saltar = check("Saltar las que ya revisé", prefs.getBoolean("saltar", true));
        CheckBox definitivo = check("Borrar definitivamente (sin papelera)", borrarDefinitivo);
        l.addView(espacio(10)); l.addView(saltar); l.addView(definitivo);

        if (!paraBorrar.isEmpty() || !paraMover.isEmpty()) {
            l.addView(espacio(14));
            Button aplicar = boton("Aplicar cambios pendientes (" + paraBorrar.size() + " borrar, " + paraMover.size() + " mover)", 0xFFE5484D);
            aplicar.setOnClickListener(v -> aplicarCambios());
            l.addView(aplicar);
        }

        l.addView(espacio(18));
        Button empezar = boton("Empezar  ➜", 0xFF4F7CFF);
        empezar.setOnClickListener(v -> {
            int t = rFotos.isChecked() ? 1 : rVideos.isChecked() ? 2 : 0;
            boolean antiguas = rAntiguas.isChecked();
            borrarDefinitivo = definitivo.isChecked();
            prefs.edit().putInt("tipo", t).putBoolean("antiguas", antiguas).putBoolean("saltar", saltar.isChecked())
                    .putBoolean("definitivo", borrarDefinitivo).apply();
            int sel = spAlbum.getSelectedItemPosition();
            String album = sel <= 0 ? null : nombresAlbum.get(sel - 1);
            lista = new ArrayList<>();
            for (Item it : todos) {
                if (t == 1 && it.video) continue;
                if (t == 2 && !it.video) continue;
                if (album != null && !album.equalsIgnoreCase(it.album.length() > 0 ? it.album : "(sin álbum)")) continue;
                if (saltar.isChecked() && revisados.contains(it.id)) continue;
                if (paraBorrar.containsKey(it.id) || paraMover.containsKey(it.id)) continue;
                lista.add(it);
            }
            if (antiguas) Collections.reverse(lista);
            if (lista.isEmpty()) { Toast.makeText(this, "No hay nada por revisar con esas opciones.", Toast.LENGTH_LONG).show(); return; }
            pos = 0; vistos = 0; historial.clear(); cache.evictAll();
            pantallaDeslizar();
        });
        l.addView(empezar);

        if (!revisados.isEmpty()) {
            l.addView(espacio(10));
            Button reiniciar = boton("Olvidar lo ya revisado", 0xFF2A2A3A);
            reiniciar.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage("Se volverán a mostrar todas las fotos, incluso las que ya revisaste. ¿Continuar?")
                    .setPositiveButton("Sí", (d, w) -> { revisados.clear(); guardarRevisados(); pantallaInicio(); })
                    .setNegativeButton("No", null).show());
            l.addView(reiniciar);
        }
        setContentView(sv);
    }

    // ---------- Pantalla de deslizar ----------
    void pantallaDeslizar() {
        pantallaActualEsFinal = false;
        LinearLayout raiz = columna();
        raiz.setBackgroundColor(0xFF111118);

        // Barra superior
        LinearLayout barra = fila();
        barra.setPadding(px(14), px(10), px(14), px(6));
        barra.setGravity(Gravity.CENTER_VERTICAL);
        TextView volver = texto("✕", 22, 0xFFCCCCDD, false);
        volver.setPadding(px(4), px(4), px(14), px(4));
        volver.setOnClickListener(v -> salir());
        contador = texto("", 15, 0xFFCCCCDD, false);
        LinearLayout.LayoutParams lpCont = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pendientes = texto("", 14, Color.WHITE, true);
        pendientes.setPadding(px(14), px(8), px(14), px(8));
        pendientes.setBackground(fondo(0xFFE5484D, 20));
        pendientes.setOnClickListener(v -> aplicarCambios());
        barra.addView(volver);
        barra.addView(contador, lpCont);
        barra.addView(pendientes);
        raiz.addView(barra);

        // Tarjeta
        FrameLayout zona = new FrameLayout(this);
        zona.setClipChildren(false);
        zona.setPadding(px(14), px(6), px(14), px(6));
        tarjeta = new FrameLayout(this);
        tarjeta.setBackground(fondo(0xFF22222F, 24));
        tarjeta.setClipToOutline(true);
        tarjeta.setElevation(px(6));
        imagen = new ImageView(this);
        imagen.setScaleType(ImageView.ScaleType.FIT_CENTER);
        tarjeta.addView(imagen, new FrameLayout.LayoutParams(-1, -1));
        play = texto("▶", 64, Color.WHITE, true);
        play.setGravity(Gravity.CENTER);
        play.setShadowLayer(12, 0, 0, Color.BLACK);
        tarjeta.addView(play, new FrameLayout.LayoutParams(-1, -1));
        etiquetaConservar = etiqueta("CONSERVAR", 0xFF2FBF71, -14);
        etiquetaBorrar = etiqueta("BORRAR", 0xFFE5484D, 14);
        etiquetaMover = etiqueta("MOVER", 0xFF4F7CFF, 0);
        FrameLayout.LayoutParams lpC = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lpC.setMargins(px(22), px(30), 0, 0);
        FrameLayout.LayoutParams lpB = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lpB.setMargins(0, px(30), px(22), 0);
        FrameLayout.LayoutParams lpM = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lpM.setMargins(0, 0, 0, px(90));
        tarjeta.addView(etiquetaConservar, lpC);
        tarjeta.addView(etiquetaBorrar, lpB);
        tarjeta.addView(etiquetaMover, lpM);
        info = texto("", 14, Color.WHITE, false);
        info.setPadding(px(16), px(28), px(16), px(14));
        GradientDrawable sombra = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xCC000000, 0x00000000});
        info.setBackground(sombra);
        tarjeta.addView(info, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        zona.addView(tarjeta, new FrameLayout.LayoutParams(-1, -1));
        raiz.addView(zona, new LinearLayout.LayoutParams(-1, 0, 1f));
        configurarGestos();

        // Botones inferiores
        LinearLayout botones = fila();
        botones.setGravity(Gravity.CENTER);
        botones.setPadding(0, px(8), 0, px(18));
        botones.addView(redondo("✕", 0xFFE5484D, 64, v -> decidir(BORRAR)));
        botones.addView(redondo("↩", 0xFF8888AA, 48, v -> deshacer()));
        botones.addView(redondo("📁", 0xFF4F7CFF, 48, v -> elegirAlbum()));
        botones.addView(redondo("♥", 0xFF2FBF71, 64, v -> decidir(CONSERVAR)));
        raiz.addView(botones);

        setContentView(raiz);
        mostrar();
    }

    TextView etiqueta(String t, int color, float rot) {
        TextView e = texto(t, 30, color, true);
        e.setPadding(px(12), px(4), px(12), px(4));
        GradientDrawable g = new GradientDrawable();
        g.setStroke(px(4), color);
        g.setCornerRadius(px(10));
        e.setBackground(g);
        e.setRotation(rot);
        e.setAlpha(0f);
        return e;
    }

    void configurarGestos() {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        tarjeta.setOnTouchListener(new View.OnTouchListener() {
            float x0, y0; boolean arrastrando;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x0 = e.getRawX(); y0 = e.getRawY(); arrastrando = false;
                        tarjeta.animate().cancel();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                        if (!arrastrando && Math.hypot(dx, dy) > slop) arrastrando = true;
                        if (arrastrando) {
                            tarjeta.setTranslationX(dx);
                            tarjeta.setTranslationY(dy);
                            tarjeta.setRotation(dx / 22f);
                            float umbral = anchoPantalla * 0.28f;
                            boolean arriba = -dy > Math.abs(dx) && dy < 0;
                            etiquetaConservar.setAlpha(!arriba && dx > 0 ? Math.min(1f, dx / umbral) : 0f);
                            etiquetaBorrar.setAlpha(!arriba && dx < 0 ? Math.min(1f, -dx / umbral) : 0f);
                            etiquetaMover.setAlpha(arriba ? Math.min(1f, -dy / umbral) : 0f);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        float dx = e.getRawX() - x0, dy = e.getRawY() - y0;
                        float umbral = anchoPantalla * 0.28f;
                        if (!arrastrando) { if (e.getActionMasked() == MotionEvent.ACTION_UP) tocarTarjeta(); return true; }
                        if (-dy > umbral && -dy > Math.abs(dx)) elegirAlbum();
                        else if (dx > umbral) decidir(CONSERVAR);
                        else if (dx < -umbral) decidir(BORRAR);
                        else regresarTarjeta();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    void regresarTarjeta() {
        tarjeta.animate().translationX(0).translationY(0).rotation(0).setDuration(180).start();
        etiquetaBorrar.animate().alpha(0).setDuration(150).start();
        etiquetaConservar.animate().alpha(0).setDuration(150).start();
        etiquetaMover.animate().alpha(0).setDuration(150).start();
    }

    void tocarTarjeta() {
        if (pos >= lista.size()) return;
        Item it = lista.get(pos);
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(it.uri, it.mime.length() > 0 ? it.mime : (it.video ? "video/*" : "image/*"));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception ex) {
            Toast.makeText(this, "No hay una app para abrir este archivo.", Toast.LENGTH_SHORT).show();
        }
    }

    void mostrar() {
        actualizarBarra();
        tarjeta.setTranslationX(0); tarjeta.setTranslationY(0); tarjeta.setRotation(0); tarjeta.setAlpha(1f);
        etiquetaBorrar.setAlpha(0); etiquetaConservar.setAlpha(0); etiquetaMover.setAlpha(0);
        if (pos >= lista.size()) { pantallaFinal(); return; }
        Item it = lista.get(pos);
        play.setVisibility(it.video ? View.VISIBLE : View.GONE);
        info.setText(descripcion(it));
        Bitmap bm = cache.get(it.id);
        imagen.setImageBitmap(bm);
        if (bm == null) cargarImagen(it, pos);
        for (int k = 1; k <= 3 && pos + k < lista.size(); k++) { Item sig = lista.get(pos + k); if (cache.get(sig.id) == null) cargarImagen(sig, pos + k); }
        tarjeta.setScaleX(0.94f); tarjeta.setScaleY(0.94f);
        tarjeta.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
    }

    final Set<Long> cargando = Collections.synchronizedSet(new HashSet<>());

    void cargarImagen(Item it, int paraPos) {
        if (!cargando.add(it.id)) return;
        hilos.execute(() -> {
            Bitmap bm = null;
            try { bm = decodificar(it); } catch (Throwable t) { /* imagen dañada o no compatible */ }
            final Bitmap res = bm;
            ui.post(() -> {
                cargando.remove(it.id);
                if (res != null) cache.put(it.id, res);
                if (pos < lista.size() && lista.get(pos).id == it.id) {
                    if (res != null) imagen.setImageBitmap(res);
                    else info.setText(descripcion(it) + "\n(No se pudo mostrar la vista previa: toca para abrir)");
                }
            });
        });
    }

    Bitmap decodificar(Item it) throws IOException {
        ContentResolver cr = getContentResolver();
        final int maxW = anchoPantalla, maxH = altoPantalla;
        if (it.video) return cr.loadThumbnail(it.uri, new Size(Math.min(maxW, 1080), Math.min(maxH, 1920)), null);
        ImageDecoder.Source src = ImageDecoder.createSource(cr, it.uri);
        return ImageDecoder.decodeBitmap(src, (decoder, informacion, s) -> {
            Size t = informacion.getSize();
            int muestra = 1;
            while (t.getWidth() / (muestra * 2) >= maxW && t.getHeight() / (muestra * 2) >= maxH / 2) muestra *= 2;
            decoder.setTargetSampleSize(muestra);
        });
    }

    String descripcion(Item it) {
        SimpleDateFormat f = new SimpleDateFormat("d 'de' MMMM yyyy, HH:mm", new Locale("es"));
        StringBuilder sb = new StringBuilder();
        sb.append(f.format(new Date(it.fecha)));
        if (it.album.length() > 0) sb.append("  ·  ").append(it.album);
        sb.append("\n").append(mb(it.tam));
        if (it.video && it.duracion > 0) { long s = it.duracion / 1000; sb.append("  ·  ").append(s / 60).append(":").append(String.format(Locale.US, "%02d", s % 60)); }
        sb.append("  ·  ").append(it.nombre);
        return sb.toString();
    }

    void actualizarBarra() {
        if (contador == null) return;
        contador.setText(Math.min(pos + 1, lista.size()) + " de " + fmt(lista.size()));
        long bytes = 0;
        for (Item it : paraBorrar.values()) bytes += it.tam;
        int n = paraBorrar.size() + paraMover.size();
        pendientes.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        pendientes.setText("Aplicar  🗑 " + paraBorrar.size() + (paraMover.isEmpty() ? "" : "  📁 " + paraMover.size()) + "  (" + mb(bytes) + ")");
    }

    void decidir(int tipo) { decidir(tipo, null); }

    void decidir(int tipo, String rutaDestino) {
        if (pos >= lista.size()) return;
        Item it = lista.get(pos);
        if (tipo == BORRAR) paraBorrar.put(it.id, it);
        if (tipo == MOVER) paraMover.put(it.id, rutaDestino);
        revisados.add(it.id);
        historial.add(new Decision(pos, tipo));
        vistos++;
        float dx = tipo == CONSERVAR ? anchoPantalla * 1.4f : tipo == BORRAR ? -anchoPantalla * 1.4f : 0;
        float dy = tipo == MOVER ? -altoPantalla : tarjeta.getTranslationY();
        (tipo == CONSERVAR ? etiquetaConservar : tipo == BORRAR ? etiquetaBorrar : etiquetaMover).setAlpha(1f);
        tarjeta.animate().translationX(dx).translationY(dy).rotation(dx / 22f).setDuration(200)
                .withEndAction(() -> { pos++; mostrar(); }).start();
        if (vistos % 25 == 0) { guardarRevisados(); guardarPendientes(); }
    }

    void deshacer() {
        if (historial.isEmpty()) { Toast.makeText(this, "No hay nada que deshacer.", Toast.LENGTH_SHORT).show(); return; }
        Decision d = historial.remove(historial.size() - 1);
        Item it = lista.get(d.pos);
        paraBorrar.remove(it.id);
        paraMover.remove(it.id);
        revisados.remove(it.id);
        pos = d.pos;
        if (pantallaActualEsFinal) pantallaDeslizar(); else mostrar();
    }

    // ---------- Mover a álbum ----------
    void elegirAlbum() {
        if (pos >= lista.size()) return;
        regresarTarjeta();
        final List<String> nombres = new ArrayList<>(rutaDeAlbum.keySet());
        String[] opciones = new String[nombres.size() + 1];
        opciones[0] = "➕  Nuevo álbum…";
        for (int i = 0; i < nombres.size(); i++) opciones[i + 1] = nombres.get(i);
        new AlertDialog.Builder(this)
                .setTitle("Mover a…")
                .setItems(opciones, (d, w) -> {
                    if (w == 0) nuevoAlbum();
                    else decidir(MOVER, rutaDeAlbum.get(nombres.get(w - 1)));
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void nuevoAlbum() {
        EditText et = new EditText(this);
        et.setHint("Nombre del álbum");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        FrameLayout marco = new FrameLayout(this);
        marco.setPadding(px(20), px(8), px(20), 0);
        marco.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Nuevo álbum")
                .setView(marco)
                .setPositiveButton("Crear y mover", (d, w) -> {
                    String n = et.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]", "");
                    if (n.length() == 0) return;
                    String ruta = "Pictures/" + n + "/";
                    rutaDeAlbum.put(n, ruta);
                    decidir(MOVER, ruta);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ---------- Aplicar cambios (una sola confirmación de Android) ----------
    void aplicarCambios() {
        if (paraBorrar.isEmpty() && paraMover.isEmpty()) { Toast.makeText(this, "No hay cambios pendientes.", Toast.LENGTH_SHORT).show(); return; }
        guardarPendientes();
        if (!paraMover.isEmpty()) {
            List<Uri> uris = new ArrayList<>();
            for (Long id : paraMover.keySet()) { Item it = porId.get(id); if (it != null) uris.add(it.uri); }
            try {
                PendingIntent pi = MediaStore.createWriteRequest(getContentResolver(), uris);
                startIntentSenderForResult(pi.getIntentSender(), REQ_WRITE, null, 0, 0, 0);
                return;
            } catch (Exception e) {
                Toast.makeText(this, "No se pudo pedir permiso para mover: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
        pedirBorrado();
    }

    void pedirBorrado() {
        if (paraBorrar.isEmpty()) { terminarAplicar(0, 0); return; }
        List<Uri> uris = new ArrayList<>();
        for (Item it : paraBorrar.values()) uris.add(it.uri);
        try {
            PendingIntent pi = borrarDefinitivo
                    ? MediaStore.createDeleteRequest(getContentResolver(), uris)
                    : MediaStore.createTrashRequest(getContentResolver(), uris, true);
            startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo pedir el borrado: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    int movidosUltimo = 0;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_WRITE) {
            if (res != RESULT_OK) { Toast.makeText(this, "Mover cancelado. Los cambios siguen pendientes.", Toast.LENGTH_LONG).show(); return; }
            final Map<Long, String> copia = new LinkedHashMap<>(paraMover);
            hilos.execute(() -> {
                int ok = 0;
                for (Map.Entry<Long, String> e : copia.entrySet()) {
                    Item it = porId.get(e.getKey());
                    if (it == null) continue;
                    try {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.RELATIVE_PATH, e.getValue());
                        if (getContentResolver().update(it.uri, v, null, null) > 0) {
                            ok++;
                            it.ruta = e.getValue();
                            String[] partes = e.getValue().split("/");
                            if (partes.length > 0) it.album = partes[partes.length - 1];
                        }
                    } catch (Exception ex) { /* se deja pendiente */ }
                }
                final int movidos = ok;
                ui.post(() -> {
                    for (Long id : copia.keySet()) paraMover.remove(id);
                    movidosUltimo = movidos;
                    guardarPendientes();
                    pedirBorrado();
                });
            });
        } else if (req == REQ_TRASH) {
            if (res != RESULT_OK) {
                Toast.makeText(this, "Borrado cancelado. Las fotos siguen marcadas.", Toast.LENGTH_LONG).show();
                actualizarBarra();
                return;
            }
            long bytes = 0;
            int n = paraBorrar.size();
            for (Item it : paraBorrar.values()) bytes += it.tam;
            Set<Long> ids = new HashSet<>(paraBorrar.keySet());
            paraBorrar.clear();
            // Quitar los borrados de las listas sin perder la posición actual
            int antes = 0;
            for (int i = 0; i < pos && i < lista.size(); i++) if (ids.contains(lista.get(i).id)) antes++;
            List<Item> nueva = new ArrayList<>();
            for (Item it : lista) if (!ids.contains(it.id)) nueva.add(it);
            lista = nueva;
            pos = Math.max(0, pos - antes);
            List<Item> t2 = new ArrayList<>();
            for (Item it : todos) if (!ids.contains(it.id)) t2.add(it);
            todos.clear(); todos.addAll(t2);
            for (Long id : ids) porId.remove(id);
            historial.clear();
            terminarAplicar(n, bytes);
        }
    }

    void terminarAplicar(int borrados, long bytes) {
        guardarPendientes();
        guardarRevisados();
        StringBuilder sb = new StringBuilder();
        if (borrados > 0) sb.append(borrados).append(borrarDefinitivo ? " borrados (" : " enviados a la papelera (").append(mb(bytes)).append(" liberados)");
        if (movidosUltimo > 0) { if (sb.length() > 0) sb.append(" · "); sb.append(movidosUltimo).append(" movidos"); }
        movidosUltimo = 0;
        if (sb.length() > 0) Toast.makeText(this, "✔ " + sb, Toast.LENGTH_LONG).show();
        if (tarjeta != null && !pantallaActualEsFinal && contador != null && tarjeta.isAttachedToWindow()) mostrar();
        else pantallaInicio();
    }

    // ---------- Final y salida ----------
    boolean pantallaActualEsFinal = false;

    void pantallaFinal() {
        pantallaActualEsFinal = true;
        guardarRevisados(); guardarPendientes();
        LinearLayout l = columna();
        l.setGravity(Gravity.CENTER);
        l.setPadding(px(28), px(28), px(28), px(28));
        l.setBackgroundColor(0xFF111118);
        l.addView(texto("🎉", 64, Color.WHITE, true));
        l.addView(texto("¡Terminaste!", 28, Color.WHITE, true));
        long bytes = 0;
        for (Item it : paraBorrar.values()) bytes += it.tam;
        TextView r = texto("Revisaste " + fmt(vistos) + " archivos.\n" + paraBorrar.size() + " marcados para borrar (" + mb(bytes) + ")" +
                (paraMover.isEmpty() ? "" : "\n" + paraMover.size() + " para mover"), 16, 0xFFBBBBCC, false);
        r.setPadding(0, px(12), 0, px(24));
        l.addView(r);
        if (!paraBorrar.isEmpty() || !paraMover.isEmpty()) {
            Button a = boton("Aplicar cambios", 0xFFE5484D);
            a.setOnClickListener(v -> aplicarCambios());
            l.addView(a);
            l.addView(espacio(10));
        }
        Button d = boton("↩  Deshacer la última", 0xFF2A2A3A);
        d.setOnClickListener(v -> deshacer());
        l.addView(d);
        l.addView(espacio(10));
        Button i = boton("Volver al inicio", 0xFF4F7CFF);
        i.setOnClickListener(v -> { pantallaActualEsFinal = false; tarjeta = null; contador = null; pantallaInicio(); });
        l.addView(i);
        setContentView(l);
    }

    void salir() {
        if (paraBorrar.isEmpty() && paraMover.isEmpty()) { tarjeta = null; contador = null; pantallaActualEsFinal = false; pantallaInicio(); return; }
        new AlertDialog.Builder(this)
                .setTitle("Cambios pendientes")
                .setMessage(paraBorrar.size() + " por borrar y " + paraMover.size() + " por mover. ¿Aplicarlos ahora?")
                .setPositiveButton("Aplicar", (dd, w) -> aplicarCambios())
                .setNeutralButton("Más tarde", (dd, w) -> { guardarPendientes(); tarjeta = null; contador = null; pantallaActualEsFinal = false; pantallaInicio(); })
                .setNegativeButton("Seguir revisando", null)
                .show();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (contador != null || pantallaActualEsFinal) salir();
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        guardarRevisados();
        guardarPendientes();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        hilos.shutdownNow();
    }

    // ---------- Guardar estado ----------
    File archivoRevisados() { return new File(getFilesDir(), "revisados.txt"); }

    void cargarRevisados() {
        revisados.clear();
        try {
            File f = archivoRevisados();
            if (!f.exists()) return;
            for (String s : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n"))
                if (s.trim().length() > 0) revisados.add(Long.parseLong(s.trim()));
        } catch (Exception e) { /* empezar de cero */ }
    }

    void guardarRevisados() {
        final List<Long> copia = new ArrayList<>(revisados);
        hilos.execute(() -> {
            StringBuilder sb = new StringBuilder();
            for (Long id : copia) sb.append(id).append('\n');
            try (FileOutputStream o = new FileOutputStream(archivoRevisados())) { o.write(sb.toString().getBytes(StandardCharsets.UTF_8)); }
            catch (IOException e) { /* no crítico */ }
        });
    }

    void guardarPendientes() {
        StringBuilder b = new StringBuilder(), m = new StringBuilder();
        for (Long id : paraBorrar.keySet()) b.append(id).append(',');
        for (Map.Entry<Long, String> e : paraMover.entrySet()) m.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        prefs.edit().putString("borrar", b.toString()).putString("mover", m.toString()).apply();
    }

    void restaurarPendientes() {
        paraBorrar.clear(); paraMover.clear();
        for (String s : prefs.getString("borrar", "").split(",")) {
            try { if (s.length() == 0) continue; Item it = porId.get(Long.parseLong(s)); if (it != null) paraBorrar.put(it.id, it); } catch (Exception e) { }
        }
        for (String s : prefs.getString("mover", "").split("\n")) {
            int k = s.indexOf('=');
            if (k <= 0) continue;
            try { long id = Long.parseLong(s.substring(0, k)); if (porId.containsKey(id)) paraMover.put(id, s.substring(k + 1)); } catch (Exception e) { }
        }
    }

    // ---------- Utilidades de interfaz ----------
    int px(float v) { return (int) (v * dp + 0.5f); }

    LinearLayout columna() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setBackgroundColor(0xFF111118); return l; }
    LinearLayout fila() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); return l; }

    TextView texto(String s, float sp, int color, boolean negrita) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (negrita) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    TextView subtitulo(String s) {
        TextView t = texto(s, 17, Color.WHITE, true);
        t.setPadding(0, px(20), 0, px(6));
        return t;
    }

    View espacio(int alto) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(1, px(alto))); return v; }

    GradientDrawable fondo(int color, int radio) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(radio));
        return g;
    }

    Button boton(String t, int color) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setBackground(fondo(color, 14));
        b.setPadding(px(16), px(14), px(16), px(14));
        b.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return b;
    }

    TextView redondo(String simbolo, int color, int tam, View.OnClickListener al) {
        TextView t = texto(simbolo, tam * 0.42f, color, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0xFF1D1D2B);
        g.setStroke(px(2), color);
        t.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(tam), px(tam));
        lp.setMargins(px(12), 0, px(12), 0);
        t.setLayoutParams(lp);
        t.setOnClickListener(al);
        return t;
    }

    RadioButton radio(String t) {
        RadioButton r = new RadioButton(this);
        r.setText(t);
        r.setTextColor(0xFFDDDDEE);
        r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        return r;
    }

    CheckBox check(String t, boolean v) {
        CheckBox c = new CheckBox(this);
        c.setText(t);
        c.setChecked(v);
        c.setTextColor(0xFFDDDDEE);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        return c;
    }

    static String fmt(long n) { return String.format(new Locale("es"), "%,d", n); }

    static String mb(long b) {
        if (b >= 1073741824L) return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
        return String.format(Locale.US, "%.1f MB", b / 1048576.0);
    }
}
