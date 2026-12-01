package com.statuskeeper.local;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ClipData;
import android.content.UriPermission;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.media.MediaMetadataRetriever;
import android.os.ParcelFileDescriptor;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import android.widget.MediaController;
import java.util.HashSet;
import java.util.Set;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Saves locally cached, already-viewed WhatsApp statuses with explicit directory
 * permission. No WhatsApp scraping, network access, accessibility tricks or root.
 */
public final class MainActivity extends Activity {
    private static final int REQUEST_FOLDER = 1001;
    private static final String PREF_NAME = "statuskeeper_settings";
    private static final String PREF_SOURCE = "selected_source";
    private static final String KEY_PERSONAL = "tree_personal";
    private static final String KEY_BUSINESS = "tree_business";
    private static final int GREEN = Color.rgb(8, 117, 73);
    private static final int PALE = Color.rgb(226, 239, 229);
    private static final int INK = Color.rgb(27, 67, 45);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbs = Executors.newFixedThreadPool(3);
    private final AtomicInteger scanGeneration = new AtomicInteger();
    private final ArrayList<StatusFile> allFiles = new ArrayList<>();
    private final ArrayList<StatusFile> visibleFiles = new ArrayList<>();
    private final LruCache<String, Bitmap> thumbnailCache = new LruCache<String, Bitmap>(12 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1, value.getByteCount() / 1024); }
    };

    private SharedPreferences prefs;
    private boolean isBusiness;
    private boolean pendingFolderBusiness, personalInstalled, businessInstalled, refreshAfterWhatsApp;
    private boolean batchRunning;
    private volatile boolean cancelBatch;
    private int page = 0; // 0 statuses, 1 saved, 2 favorites
    private final Set<String> selected = new HashSet<>();
    private Button cancelButton, selectionButton;
    private boolean initialResume = true;
    private boolean dark;
    private LocalLibrary library;
    private boolean unsavedOnly;
    private String searchQuery="", albumFilter="";
    private int sortMode;
    private boolean foreground;
    private final Set<String> seenStatuses = new HashSet<>();
    private final Set<String> saving = new HashSet<>();
    private static final Object SAVE_LOCK = new Object();
    private Button unsavedButton;
    private int filter = 0; // 0 all, 1 images, 2 videos
    private TextView folderInfo, counterText, emptyText;
    private GridView grid;
    private Button personalButton, businessButton, allFilter, imagesFilter, videosFilter, saveAllButton;
    private ProgressBar progressBar;
    private StatusAdapter adapter;

    private static final class StatusFile {
        final Uri uri;
        final String name;
        final String mime;
        final long modified;
        final long size;
        final boolean video;
        StatusFile(Uri uri, String name, String mime, long modified, long size, boolean video) {
            this.uri = uri;
            this.name = name;
            this.mime = mime;
            this.modified = modified;
            this.size = size;
            this.video = video;
        }
        String fingerprint() {
            return "saved_" + uri.toString() + "|" + modified + "|" + size;
        }
    }

    private static final class DocRow {
        final String id, name, mime;
        final long modified, size;
        DocRow(String id, String name, String mime, long modified, long size) {
            this.id = id;
            this.name = name;
            this.mime = mime;
            this.modified = modified;
            this.size = size;
        }
        boolean directory() { return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime); }
    }

    @Override protected void attachBaseContext(android.content.Context base) {
        SharedPreferences p = base.getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        int appearance = p.getInt("appearance", 0);
        android.content.res.Configuration cfg = new android.content.res.Configuration(base.getResources().getConfiguration());
        if (appearance != 2) {
            int mode = appearance == 1 ? android.content.res.Configuration.UI_MODE_NIGHT_NO : android.content.res.Configuration.UI_MODE_NIGHT_YES;
            cfg.uiMode = (cfg.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK) | mode;
        }
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        dark = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        setContentView(R.layout.activity_main);
        library = new LocalLibrary(this);
        isBusiness = prefs.getBoolean(PREF_SOURCE, false);
        detectInstalledSources();
        pendingFolderBusiness = isBusiness;
        if (savedInstanceState != null) {
            pendingFolderBusiness = savedInstanceState.getBoolean("pending_folder_business",isBusiness);
            refreshAfterWhatsApp = savedInstanceState.getBoolean("refresh_after_whatsapp",false);
            pendingTool=savedInstanceState.getInt("pending_tool",-1);
            filter = savedInstanceState.getInt("filter", 0);
            unsavedOnly = savedInstanceState.getBoolean("unsaved", false);
        }
        View root = findViewById(R.id.root);
        // API 35+ draws behind system bars; keep actions out of their touch areas.
        if (Build.VERSION.SDK_INT >= 35) {
            int left = root.getPaddingLeft(), right = root.getPaddingRight();
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(left, bars.top, right, bars.bottom);
                return insets;
            });
            root.requestApplyInsets();
        }
        folderInfo = findViewById(R.id.folderInfo);
        counterText = findViewById(R.id.counterText);
        emptyText = findViewById(R.id.emptyText);
        grid = findViewById(R.id.grid);
        progressBar = findViewById(R.id.progressBar);
        saveAllButton = findViewById(R.id.saveAllButton);
        personalButton = findViewById(R.id.personalButton);
        businessButton = findViewById(R.id.businessButton);
        allFilter = findViewById(R.id.allFilter);
        imagesFilter = findViewById(R.id.imagesFilter);
        videosFilter = findViewById(R.id.videosFilter);
        adapter = new StatusAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (position < visibleFiles.size()) {
                StatusFile f = visibleFiles.get(position);
                if (!selected.isEmpty()) toggleSelection(f); else showPreview(f);
            }
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < visibleFiles.size()) toggleSelection(visibleFiles.get(position));
            return true;
        });
        selectionButton = findViewById(R.id.selectionButton);
        selectionButton.setOnClickListener(v -> selectionMenu());
        cancelButton = findViewById(R.id.cancelButton);
        cancelButton.setOnClickListener(v -> cancelBatch = true);
        findViewById(R.id.homeTab).setOnClickListener(v -> setPage(0));
        findViewById(R.id.savedTab).setOnClickListener(v -> setPage(1));
        findViewById(R.id.favoritesTab).setOnClickListener(v -> setPage(2));
        findViewById(R.id.toolsTab).setOnClickListener(v -> toolsMenu());
        findViewById(R.id.settingsTab).setOnClickListener(v -> settingsMenu());
        root.setBackgroundColor(getColor(R.color.screen));
        int bars = dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(bars);
        grid.setNumColumns(prefs.getInt("gallery_shape",0)==2?1:Math.max(2, Math.min(4, prefs.getInt("grid_columns", 3))));
        progressBar.setProgressTintList(ColorStateList.valueOf(accentColor()));
        ((ImageView)findViewById(R.id.headerLogo)).setImageTintList(ColorStateList.valueOf(dark ? Color.rgb(178,165,255) : accentColor()));
        ((ImageView)findViewById(R.id.emptyIcon)).setImageTintList(ColorStateList.valueOf(dark ? Color.rgb(178,165,255) : accentColor()));
        personalButton.setOnClickListener(v -> switchSource(false));
        businessButton.setOnClickListener(v -> switchSource(true));
        findViewById(R.id.connectButton).setOnClickListener(v -> chooseFolder());
        findViewById(R.id.openWhatsAppButton).setOnClickListener(v -> openWhatsApp());
        findViewById(R.id.refreshButton).setOnClickListener(v -> loadStatuses());
        findViewById(R.id.emptyAction).setOnClickListener(v -> {
            if (page != 0) return;
            if (storedTree() == null) chooseFolder();
            else if (allFiles.isEmpty() && sourceInstalled()) openWhatsApp();
            else loadStatuses();
        });
        allFilter.setOnClickListener(v -> switchFilter(0));
        imagesFilter.setOnClickListener(v -> switchFilter(1));
        videosFilter.setOnClickListener(v -> switchFilter(2));
        unsavedButton = findViewById(R.id.unsavedButton);
        unsavedButton.setOnClickListener(v -> {
            unsavedOnly = !unsavedOnly;
            updateButtons();
            applyFilter();
        });
        saveAllButton.setOnClickListener(v -> saveVisible());
        findViewById(R.id.searchButton).setOnClickListener(v->searchMenu());
        findViewById(R.id.sortButton).setOnClickListener(v->sortMenu());
        findViewById(R.id.albumsButton).setOnClickListener(v->albumsMenu());
        final float[] down={0,0};
        grid.setOnTouchListener((v,event)->{
            if(event.getAction()==android.view.MotionEvent.ACTION_DOWN){down[0]=event.getX();down[1]=event.getY();}
            if(event.getAction()==android.view.MotionEvent.ACTION_UP && event.getY()-down[1]>settingsDp(100)
                && Math.abs(event.getX()-down[0])<settingsDp(60) && grid.getFirstVisiblePosition()==0 && grid.getChildCount()>0 && grid.getChildAt(0).getTop()>=0){
                if(!batchRunning && saving.isEmpty())loadStatuses();return true;
            }return false;
        });
        updateButtons();
        loadStatuses();
        if(!prefs.getBoolean("onboarding_done",false)) showOnboarding();
    }

    private void showOnboarding(){
        new android.app.AlertDialog.Builder(this).setTitle("مرحبًا بك في StatusKeeper")
            .setMessage("١. افتح واتساب وشاهد الحالة.\n٢. اضغط ربط واتساب واسمح بمجلد Media.\n٣. ارجع للتطبيق واحفظ ما تريد بإذن صاحبه.\n\nملفاتك تظل على هاتفك.")
            .setPositiveButton("فهمت",(d,w)->prefs.edit().putBoolean("onboarding_done",true).apply()).show();
    }
    @Override protected void onPause(){foreground=false;super.onPause();}
    @Override protected void onResume() {
        super.onResume(); foreground=true;
        if (initialResume) { initialResume = false; return; }
        if (prefs != null && !batchRunning && saving.isEmpty()) {
            boolean previousSource = isBusiness;
            detectInstalledSources(); updateButtons();
            if (refreshAfterWhatsApp || previousSource != isBusiness || prefs.getBoolean("auto_refresh",true)) {
                refreshAfterWhatsApp = false; loadStatuses();
            }
        }
    }
    private void setPage(int next) {
        if (batchRunning || !saving.isEmpty()) { toast("انتظر انتهاء الحفظ"); return; }
        page = next; selected.clear(); unsavedOnly = false; albumFilter=""; searchQuery="";
        findViewById(R.id.sourceControls).setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.connectControls).setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        unsavedButton.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        saveAllButton.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        updateButtons(); loadStatuses();
    }
    private void searchMenu(){
        android.widget.EditText input=new android.widget.EditText(this);input.setSingleLine(true);input.setHint("اسم الملف");input.setText(searchQuery);
        new android.app.AlertDialog.Builder(this).setTitle("بحث").setView(input).setPositiveButton("بحث",(d,w)->{searchQuery=input.getText().toString().trim();applyFilter();})
            .setNeutralButton("مسح",(d,w)->{searchQuery="";applyFilter();}).setNegativeButton("إلغاء",null).show();
    }
    private void sortMenu(){
        new android.app.AlertDialog.Builder(this).setTitle("ترتيب الحالات").setSingleChoiceItems(new String[]{"الأحدث","الأقدم","الأكبر حجمًا","الاسم"},sortMode,(d,w)->{sortMode=w;d.dismiss();applyFilter();}).setNegativeButton("إلغاء",null).show();
    }
    private void albumsMenu(){
        ArrayList<String> names=library.albums();names.add(0,"كل الألبومات");
        new android.app.AlertDialog.Builder(this).setTitle("الألبومات").setItems(names.toArray(new String[0]),(d,w)->{albumFilter=w==0?"":names.get(w);applyFilter();}).show();
    }
    private void trashMenu(){
        ArrayList<LocalLibrary.Entry> rows=library.trashed();
        if(rows.isEmpty()){toast("سلة المحذوفات فارغة");return;}
        String[] names=new String[rows.size()];for(int i=0;i<rows.size();i++)names[i]=rows.get(i).name;
        new android.app.AlertDialog.Builder(this).setTitle("سلة المحذوفات").setItems(names,(d,w)->{
            LocalLibrary.Entry e=rows.get(w);
            new android.app.AlertDialog.Builder(this).setTitle(e.name).setItems(new String[]{"استعادة","حذف نهائي"},(a,b)->{
                if(b==0){try{library.trash(e.uri,false);toast("تمت الاستعادة");loadStatuses();}catch(Exception ex){toast("تعذرت الاستعادة");}}
                else new android.app.AlertDialog.Builder(this).setTitle("حذف نهائي؟").setPositiveButton("حذف",(x,y)->{try{library.delete(e.uri);toast("تم الحذف");}catch(Exception ex){toast("تعذر الحذف");}}).setNegativeButton("إلغاء",null).show();
            }).show();
        }).show();
    }
    private void toggleSelection(StatusFile file) {
        String k = file.uri.toString();
        if (!selected.add(k)) selected.remove(k);
        applyFilter();
    }
    private ArrayList<StatusFile> selection() {
        ArrayList<StatusFile> out = new ArrayList<>();
        for (StatusFile f : visibleFiles) if (selected.contains(f.uri.toString())) out.add(f);
        return out;
    }
    private void selectionMenu() {
        new android.app.AlertDialog.Builder(this).setTitle("تحديد الحالات")
            .setItems(new String[]{"تحديد الكل", "إلغاء التحديد", "حفظ المحدد", "مشاركة المحدد"}, (d, which) -> {
                if (which == 0) { for (StatusFile f : visibleFiles) selected.add(f.uri.toString()); applyFilter(); }
                else if (which == 1) { selected.clear(); applyFilter(); }
                else if (which == 2 && page == 0) saveBatch(selection());
                else if (which == 3) shareMany(selection());
            }).show();
    }
    private void shareMany(ArrayList<StatusFile> files) {
        if (files.isEmpty()) { toast("حدد الملفات أولًا"); return; }
        ArrayList<Uri> uris = new ArrayList<>();
        for (StatusFile f : files) uris.add(f.uri);
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*");
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData clip = ClipData.newRawUri("StatusKeeper", uris.get(0));
        for (int i=1; i<uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        intent.setClipData(clip); intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(intent, "مشاركة الحالات")); }
        catch (Exception ex) { toast("تعذرت المشاركة"); }
    }
    private static final int REQUEST_TOOL_MEDIA=1002;
    private int pendingTool=-1;
    private MediaEditor editor;
    private void toolsMenu() {
        String[] tools={"مراسلة مباشرة","استخراج لقطة من فيديو","تدوير صورة","قص صورة مربعة","تغيير مقاس الصورة","قص الفيديو","تقسيم الفيديو","ضغط الفيديو","استخراج الصوت","إنشاء حالة نصية","إنشاء QR","قراءة QR من صورة"};
        new android.app.AlertDialog.Builder(this).setTitle("أدوات StatusKeeper").setItems(tools,(d,w)->{
            if(w==0){directMessage();return;}
            if(w==9){textStatus(false);return;}
            if(w==10){textStatus(true);return;}
            ArrayList<StatusFile> chosen=selection();
            boolean video=w==1||(w>=5&&w<=8);
            if(chosen.size()==1 && chosen.get(0).video==video){runTool(w,chosen.get(0).uri);return;}
            pendingTool=w;
            Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(video?"video/*":"image/*").addCategory(Intent.CATEGORY_OPENABLE);
            pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{startActivityForResult(pick,REQUEST_TOOL_MEDIA);}catch(Exception e){toast("تعذر فتح منتقي الملفات");}
        }).show();
    }
    private void textStatus(boolean qr){
        android.widget.EditText input=new android.widget.EditText(this);input.setHint(qr?"الرابط أو النص":"اكتب الحالة");input.setMaxLines(8);
        new android.app.AlertDialog.Builder(this).setTitle(qr?"إنشاء QR":"إنشاء حالة نصية").setView(input).setPositiveButton("إنشاء",(d,w)->{
            String value=input.getText().toString().trim();if(value.isEmpty()){toast("اكتب نصًا أولًا");return;}
            int accent=accentColor();io.execute(()->{try{Bitmap image=qr?MediaEditor.qr(value):MediaEditor.textCard(value,accent);library.saveBitmap(image);image.recycle();ui.post(()->{toast("تم الحفظ في المعرض");if(page!=0)loadStatuses();});}catch(Exception e){ui.post(()->toast("تعذر إنشاء الصورة"));}});
        }).setNegativeButton("إلغاء",null).show();
    }
    private void runTool(int tool,Uri uri){
        if(tool==5){LinearLayout inputs=new LinearLayout(this);inputs.setOrientation(LinearLayout.VERTICAL);
            android.widget.EditText start=new android.widget.EditText(this),end=new android.widget.EditText(this);
            start.setHint("بداية بالثواني");end.setHint("نهاية بالثواني");start.setInputType(2);end.setInputType(2);start.setText("0");inputs.addView(start);inputs.addView(end);
            new android.app.AlertDialog.Builder(this).setTitle("قص الفيديو").setView(inputs).setPositiveButton("حفظ",(d,w)->{try{long s=Long.parseLong(start.getText().toString()),e=Long.parseLong(end.getText().toString());if(s<0||e<=s||e>86400)throw new Exception();startVideo(uri,5,s*1000,e*1000,0);}catch(Exception ex){toast("حدد وقت بداية ونهاية صحيحين");}}).setNegativeButton("إلغاء",null).show();return;}
        if(tool==6){new android.app.AlertDialog.Builder(this).setTitle("مدة كل جزء").setItems(new String[]{"15 ثانية","30 ثانية","60 ثانية"},(d,w)->startVideo(uri,6,0,0,new int[]{15,30,60}[w])).show();return;}
        if(tool==7){new android.app.AlertDialog.Builder(this).setTitle("جودة الضغط").setItems(new String[]{"360p","480p","720p"},(d,w)->startVideo(uri,7,0,0,new int[]{360,480,720}[w])).show();return;}
        if(tool==8){startVideo(uri,8,0,0,0);return;}
        if(tool==1){android.widget.EditText time=new android.widget.EditText(this);time.setInputType(2);time.setText("0");
            new android.app.AlertDialog.Builder(this).setTitle("وقت اللقطة بالثواني").setView(time).setPositiveButton("استخراج",(d,w)->{try{imageTool(uri,tool,Long.parseLong(time.getText().toString()));}catch(Exception e){toast("وقت غير صحيح");}}).setNegativeButton("إلغاء",null).show();return;}
        if(tool==4){new android.app.AlertDialog.Builder(this).setTitle("أقصى طول للصورة").setItems(new String[]{"720 px","1080 px","1600 px"},(d,w)->imageTool(uri,tool,new int[]{720,1080,1600}[w])).show();return;}
        imageTool(uri,tool,0);
    }
    private void imageTool(Uri uri,int tool,long value){
        io.execute(()->{try{
            Bitmap image;
            if(tool==1){MediaMetadataRetriever r=new MediaMetadataRetriever();try{r.setDataSource(this,uri);image=r.getFrameAtTime(MediaRules.secondsToUs(value),MediaMetadataRetriever.OPTION_CLOSEST);}finally{r.release();}}
            else image=MediaEditor.decode(this,uri);
            if(image==null)throw new IOException("Decode failed");
            if(tool==11){String result=MediaEditor.readQr(image);image.recycle();ui.post(()->{if(!isDestroyed())new android.app.AlertDialog.Builder(this).setTitle("محتوى QR").setMessage(result).setPositiveButton("نسخ",(d,w)->{android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);clipboard.setPrimaryClip(ClipData.newPlainText("QR",result));}).setNegativeButton("إغلاق",null).show();});return;}
            Bitmap edited=image;
            if(tool==2){android.graphics.Matrix m=new android.graphics.Matrix();m.postRotate(90);edited=Bitmap.createBitmap(image,0,0,image.getWidth(),image.getHeight(),m,true);}
            else if(tool==3){int n=Math.min(image.getWidth(),image.getHeight());edited=Bitmap.createBitmap(image,(image.getWidth()-n)/2,(image.getHeight()-n)/2,n,n);}
            else if(tool==4){float ratio=Math.min(1f,(float)value/Math.max(image.getWidth(),image.getHeight()));edited=Bitmap.createScaledBitmap(image,Math.max(1,Math.round(image.getWidth()*ratio)),Math.max(1,Math.round(image.getHeight()*ratio)),true);}
            library.saveBitmap(edited);if(edited!=image)edited.recycle();image.recycle();
            ui.post(()->{toast("تم حفظ الصورة الجديدة");if(page!=0)loadStatuses();});
        }catch(Exception e){ui.post(()->toast(tool==11?"لم يتم العثور على QR واضح":"تعذر تعديل الصورة"));}});
    }
    private void startVideo(Uri uri,int tool,long start,long end,int param){
        if(editor!=null){toast("انتظر انتهاء المعالجة");return;}
        editor=new MediaEditor(this,library);
        MediaEditor current=editor;
        current.export(uri,tool,start,end,param,()->{editor=null;if(!isDestroyed()&&page!=0)loadStatuses();});
    }
    private void directMessage() {
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        android.widget.EditText phone = new android.widget.EditText(this);
        phone.setHint("رقم دولي مع مفتاح الدولة"); phone.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        android.widget.EditText msg = new android.widget.EditText(this); msg.setHint("رسالة اختيارية");
        content.addView(phone); content.addView(msg);
        new android.app.AlertDialog.Builder(this).setTitle("مراسلة مباشرة").setView(content)
            .setPositiveButton("فتح واتساب", (d,w) -> {
                String number = phone.getText().toString().replaceAll("[^0-9]", "");
                if (!number.matches("[1-9][0-9]{6,14}")) { toast("اكتب الرقم الدولي الصحيح"); return; }
                Uri link = Uri.parse("https://wa.me/"+number).buildUpon().appendQueryParameter("text",msg.getText().toString()).build();
                try { startActivity(new Intent(Intent.ACTION_VIEW,link)); } catch(Exception ex){toast("لا يوجد تطبيق لفتح الرابط");}
            }).setNegativeButton("إلغاء",null).show();
    }
    private void editImage(StatusFile file, boolean frame) {
        io.execute(() -> {
            try {
                Bitmap original;
                if (frame) {
                    MediaMetadataRetriever reader = new MediaMetadataRetriever();
                    try { reader.setDataSource(this,file.uri); original=reader.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC); }
                    finally { reader.release(); }
                } else original = getThumbnail(file, 1600, 1600);
                if (original == null) throw new IOException("Decode failed");
                Bitmap result = original;
                if (!frame) { android.graphics.Matrix matrix = new android.graphics.Matrix(); matrix.postRotate(90);
                    result = Bitmap.createBitmap(original,0,0,original.getWidth(),original.getHeight(),matrix,true); }
                library.saveBitmap(result);
                ui.post(() -> { toast("تم حفظ الصورة الناتجة"); if(page!=0)loadStatuses(); });
            } catch (Exception ex) { ui.post(() -> toast("تعذر تعديل الملف")); }
        });
    }
    private static final String[] ACCENT_NAMES = {"بنفسجي Midnight", "أخضر Emerald", "أزرق Ocean", "ذهبي", "وردي"};
    private static final int[] ACCENTS = {0xff6553d9, 0xff087a60, 0xff2459c4, 0xff8a641c, 0xffad3766};
    private int accentColor() {
        return ACCENTS[Math.max(0, Math.min(ACCENTS.length-1, prefs.getInt("accent", 0)))];
    }
    private int settingsDp(float dp) { return (int)(dp * getResources().getDisplayMetrics().density + 0.5f); }
    private android.graphics.drawable.GradientDrawable settingsShape(int color, int radius) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color); d.setCornerRadius(settingsDp(radius)); return d;
    }
    private TextView settingsText(String label, int size, boolean bold, int color) {
        TextView t = new TextView(this);
        t.setText(label); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }
    private LinearLayout settingsGroup(LinearLayout host, String title) {
        TextView heading = settingsText(title, 13, true, getColor(R.color.muted));
        heading.setPadding(settingsDp(4), settingsDp(16), 0, settingsDp(8)); host.addView(heading);
        LinearLayout group = new LinearLayout(this); group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(settingsShape(getColor(R.color.surface), 20));
        host.addView(group, new LinearLayout.LayoutParams(-1,-2));
        return group;
    }
    private void settingsRow(LinearLayout group, int icon, String title, String subtitle, Runnable action) {
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL); row.setPadding(settingsDp(14), settingsDp(11), settingsDp(14), settingsDp(11));
        row.setMinimumHeight(settingsDp(66)); row.setClickable(true); row.setFocusable(true);
        row.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x307766f4), null, settingsShape(Color.WHITE,14)));
        ImageView image = new ImageView(this); image.setImageResource(icon); image.setImageTintList(ColorStateList.valueOf(dark ? 0xffb8a9ff : accentColor()));
        image.setBackground(settingsShape(getColor(R.color.soft), 12)); image.setPadding(settingsDp(10),settingsDp(10),settingsDp(10),settingsDp(10));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(settingsDp(42),settingsDp(42)); ip.setMarginEnd(settingsDp(12)); row.addView(image,ip);
        LinearLayout labels = new LinearLayout(this); labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(settingsText(title,15,true,getColor(R.color.ink)));
        if (!subtitle.isEmpty()) { TextView detail=settingsText(subtitle,12,false,getColor(R.color.muted)); detail.setPadding(0,settingsDp(3),0,0); labels.addView(detail); }
        row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        TextView arrow=settingsText("‹",23,false,getColor(R.color.muted)); arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); row.addView(arrow);
        row.setOnClickListener(v -> action.run()); group.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    private void settingsInfo(String title,String message) {
        new android.app.AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("حسنًا",null).show();
    }
    private void settingsChoice(Dialog screen,String title,String[] choices,int current,String key,int offset) {
        new android.app.AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(choices,current,(d,which)->{
            d.dismiss(); screen.dismiss(); prefs.edit().putInt(key,which+offset).apply(); recreate();
        }).setNegativeButton("إلغاء",null).show();
    }
    private void settingsMenu() {
        if (batchRunning || !saving.isEmpty()) { toast("انتظر انتهاء الحفظ"); return; }
        Dialog screen = new Dialog(this, dark ? R.style.AppThemeDark : R.style.AppTheme);
        LinearLayout shell = new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL); shell.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        shell.setBackgroundColor(getColor(R.color.screen)); shell.setPadding(settingsDp(16),settingsDp(12),settingsDp(16),settingsDp(8));
        if (Build.VERSION.SDK_INT >= 35) {
            shell.setOnApplyWindowInsetsListener((v,insets)->{ Insets b=insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(settingsDp(16)+b.left,settingsDp(12)+b.top,settingsDp(16)+b.right,settingsDp(8)+b.bottom); return insets; });
        }
        LinearLayout toolbar = new LinearLayout(this); toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title=settingsText("الإعدادات",24,true,getColor(R.color.ink)); toolbar.addView(title,new LinearLayout.LayoutParams(0,settingsDp(50),1));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button close = new Button(new android.view.ContextThemeWrapper(this,R.style.FlatButton));
        close.setText("رجوع"); close.setOnClickListener(v->screen.dismiss()); paint(close,false); toolbar.addView(close,new LinearLayout.LayoutParams(settingsDp(80),settingsDp(44)));
        shell.addView(toolbar);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this); scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout host=new LinearLayout(this); host.setOrientation(LinearLayout.VERTICAL); scroll.addView(host);
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        int appearance=Math.max(0,Math.min(2,prefs.getInt("appearance",0)));
        String[] appearances={"داكن Midnight","فاتح","حسب النظام"};
        int currentAccent=Math.max(0,Math.min(ACCENTS.length-1,prefs.getInt("accent",0)));
        LinearLayout group=settingsGroup(host,"المظهر والتخصيص");
        settingsRow(group,R.drawable.ic_palette,"لون التطبيق",ACCENT_NAMES[currentAccent],()->settingsChoice(screen,"لون التطبيق",ACCENT_NAMES,currentAccent,"accent",0));
        settingsRow(group,R.drawable.ic_moon,"المظهر",appearances[appearance],()->settingsChoice(screen,"المظهر",appearances,appearance,"appearance",0));
        int shape=Math.max(0,Math.min(2,prefs.getInt("gallery_shape",0)));
        String[] shapes={"مربعات","مستطيلات","قائمة"};
        settingsRow(group,R.drawable.ic_gallery,"شكل المعرض",shapes[shape],()->settingsChoice(screen,"شكل المعرض",shapes,shape,"gallery_shape",0));
        int cols=Math.max(2,Math.min(4,prefs.getInt("grid_columns",3)));
        settingsRow(group,R.drawable.ic_tools,"عدد الأعمدة",cols+" أعمدة",()->settingsChoice(screen,"عرض الحالات",new String[]{"عمودان","3 أعمدة","4 أعمدة"},cols-2,"grid_columns",2));
        group=settingsGroup(host,"الحفظ والتخزين");
        boolean autoSave=prefs.getBoolean("auto_save",false);
        settingsRow(group,R.drawable.ic_folder,"الحفظ التلقائي",autoSave?"مفعّل أثناء فتح التطبيق":"متوقف",()->{
            if(autoSave){prefs.edit().putBoolean("auto_save",false).apply();screen.dismiss();settingsMenu();}
            else new android.app.AlertDialog.Builder(this).setTitle("تفعيل الحفظ التلقائي؟")
                .setMessage("سيحفظ الحالات المتاحة عند تحديث التطبيق. تأكد من إذن أصحاب الحالات. لا يعمل في الخلفية المغلقة.")
                .setPositiveButton("تفعيل",(d,w)->{prefs.edit().putBoolean("auto_save",true).apply();screen.dismiss();loadStatuses();})
                .setNegativeButton("إلغاء",null).show();
        });
        boolean alerts=prefs.getBoolean("status_alerts",false);
        boolean haptic=prefs.getBoolean("save_haptic",true);
        settingsRow(group,R.drawable.ic_info,"اهتزاز عند الحفظ",haptic?"مفعّل":"متوقف",()->{prefs.edit().putBoolean("save_haptic",!haptic).apply();screen.dismiss();settingsMenu();});
        settingsRow(group,R.drawable.ic_info,"تنبيهات الحالات الجديدة",alerts?"مفعّل عند التحديث":"متوقف",()->{
            prefs.edit().putBoolean("status_alerts",!alerts).apply();
            if(!alerts && Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},1100);
            screen.dismiss();settingsMenu();
        });
        settingsRow(group,R.drawable.ic_storage,"سلة المحذوفات","استعادة أو حذف نهائي",()->{screen.dismiss();trashMenu();});
        settingsRow(group,R.drawable.ic_gallery,"إحصائيات المكتبة","عدد الملفات والمساحة",()->{long bytes=0;ArrayList<LocalLibrary.Entry> rows=library.entries(false);for(LocalLibrary.Entry e:rows)bytes+=e.size;settingsInfo("المكتبة",rows.size()+" ملف • "+String.format(Locale.US,"%.2f MB",bytes/1048576.0));});
        settingsRow(group,R.drawable.ic_info,"شرح الربط","طريقة الاستخدام",()->{screen.dismiss();showOnboarding();});
        settingsRow(group,R.drawable.ic_folder,"مكان الحفظ","Pictures/StatusKeeper · Movies/StatusKeeper",()->settingsInfo("مكان الحفظ","تظهر الصور والفيديوهات المحفوظة في معرض الهاتف داخل مجلد StatusKeeper."));
        boolean auto=prefs.getBoolean("auto_refresh",true);
        settingsRow(group,R.drawable.ic_refresh,"التحديث عند العودة",auto?"مفعّل":"متوقف",()->{
            prefs.edit().putBoolean("auto_refresh",!auto).apply(); screen.dismiss(); settingsMenu();
        });
        settingsRow(group,R.drawable.ic_storage,"الذاكرة المؤقتة",String.format(Locale.US,"%.1f MB",thumbnailCache.size()/1024.0),()->{
            thumbnailCache.evictAll(); adapter.notifyDataSetChanged(); toast("تم مسح الصور المصغرة المؤقتة"); screen.dismiss(); settingsMenu();
        });
        group=settingsGroup(host,"الأمان والخصوصية");
        settingsRow(group,R.drawable.ic_shield,"الخزنة المشفرة","بصمة أو قفل الجهاز",()->{screen.dismiss();startActivity(new Intent(this,VaultActivity.class));});
        settingsRow(group,R.drawable.ic_shield,"الخصوصية","الملفات على جهازك فقط",()->settingsInfo("الخصوصية","التطبيق يحفظ الملفات محليًا ولا يرفعها إلى خادم. الوصول إلى الحالات يتطلب إذن المجلد. احفظ فقط الحالات التي لديك إذن بحفظها."));
        group=settingsGroup(host,"التطبيق والدعم");
        settingsRow(group,R.drawable.ic_share,"مشاركة التطبيق","رابط Google Play بعد النشر",()->{
            Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"StatusKeeper — https://play.google.com/store/apps/details?id="+getPackageName()); startActivity(Intent.createChooser(share,"مشاركة التطبيق"));
        });
        settingsRow(group,R.drawable.ic_info,"عن التطبيق","StatusKeeper V1.8 · نسخة تجريبية",()->settingsInfo("StatusKeeper V1.8","حافظ حالات محلي مستقل، غير تابع لواتساب. هذه نسخة تجريبية من التطبيق."));
        screen.setContentView(shell); screen.show();
        Window win=screen.getWindow(); if(win!=null){win.setLayout(-1,-1); win.setBackgroundDrawable(new ColorDrawable(getColor(R.color.screen))); win.getDecorView().setSystemUiVisibility(dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);}
        shell.requestApplyInsets();
    }
    private void switchSource(boolean business) {
        if (isBusiness == business) return;
        isBusiness = business;
        prefs.edit().putBoolean(PREF_SOURCE, business).apply();
        updateButtons();
        loadStatuses();
    }

    private void switchFilter(int next) {
        filter = next;
        updateButtons();
        applyFilter();
    }

    private void paint(Button button, boolean selected) {
        int active = selected ? accentColor() : getColor(R.color.soft);
        button.setBackgroundTintList(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{getColor(R.color.soft),active}));
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{getColor(R.color.muted),selected ? Color.WHITE : getColor(R.color.ink)}));
        button.setCompoundDrawableTintList(ColorStateList.valueOf(selected ? Color.WHITE : getColor(R.color.muted)));
    }

    private void updateButtons() {
        personalButton.setVisibility(businessInstalled && !personalInstalled ? View.GONE : View.VISIBLE);
        businessButton.setVisibility(personalInstalled && !businessInstalled ? View.GONE : View.VISIBLE);
        paint(personalButton, !isBusiness);
        paint(businessButton, isBusiness);
        paint(allFilter, filter == 0);
        paint(imagesFilter, filter == 1);
        paint(videosFilter, filter == 2);
        paint(unsavedButton, unsavedOnly);
        paint(saveAllButton, true);
        Button connect = findViewById(R.id.connectButton);
        paint(connect, page == 0 && storedTree() == null);
        connect.setText(storedTree() == null ? "ربط واتساب" : "إعادة الربط");
        Button openButton = findViewById(R.id.openWhatsAppButton);
        openButton.setVisibility(page == 0 && sourceInstalled() ? View.VISIBLE : View.GONE);
        paint(openButton, false);
        paint(findViewById(R.id.refreshButton), false);
        paint(selectionButton, false);
        paint(findViewById(R.id.searchButton), !searchQuery.isEmpty());
        paint(findViewById(R.id.sortButton), sortMode!=0);
        paint(findViewById(R.id.albumsButton), !albumFilter.isEmpty());
        findViewById(R.id.albumsButton).setVisibility(page==0?View.GONE:View.VISIBLE);
        paint(findViewById(R.id.emptyAction), true);
        paint(findViewById(R.id.homeTab), page == 0);
        paint(findViewById(R.id.savedTab), page == 1);
        paint(findViewById(R.id.favoritesTab), page == 2);
        paint(findViewById(R.id.toolsTab), false);
        paint(findViewById(R.id.settingsTab), false);
        ((TextView)findViewById(R.id.pageTitle)).setText(page == 0 ? "حافظ الحالات" : page == 1 ? "المحفوظات" : "المفضلة");
    }

    private static String sourcePackage(boolean business) { return business ? "com.whatsapp.w4b" : "com.whatsapp"; }
    private String sourceLabel() { return isBusiness ? "واتساب بيزنس" : "واتساب"; }
    private boolean packageInstalled(String packageName) {
        try { getPackageManager().getPackageInfo(packageName, 0); return true; }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { return false; }
    }
    private boolean sourceInstalled() { return isBusiness ? businessInstalled : personalInstalled; }
    private void detectInstalledSources() {
        personalInstalled = packageInstalled(sourcePackage(false));
        businessInstalled = packageInstalled(sourcePackage(true));
        if (personalInstalled != businessInstalled && isBusiness != businessInstalled) {
            isBusiness = businessInstalled;
            prefs.edit().putBoolean(PREF_SOURCE, isBusiness).apply();
        }
    }
    private void openWhatsApp() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(sourcePackage(isBusiness));
            if (launch == null) { toast("نسخة "+sourceLabel()+" غير متاحة على هذا الهاتف"); return; }
            refreshAfterWhatsApp = true; startActivity(launch);
        } catch (Exception e) { refreshAfterWhatsApp = false; toast("تعذر فتح "+sourceLabel()); }
    }
    private String currentKey() { return folderKey(isBusiness); }
    private static String folderKey(boolean business) { return business ? KEY_BUSINESS : KEY_PERSONAL; }
    private static String modernMedia(boolean business) {
        return "Android/media/" + sourcePackage(business) + "/" + (business ? "WhatsApp Business" : "WhatsApp") + "/Media";
    }
    private static String legacyMedia(boolean business) { return (business ? "WhatsApp Business" : "WhatsApp") + "/Media"; }
    // Only accept the requested source's folders; never scan a generic storage root.
    private static boolean matchesSourceTree(Uri uri, boolean business) {
        try {
            if (!DocumentsContract.isTreeUri(uri)) return false;
            String docId = DocumentsContract.getTreeDocumentId(uri);
            int colon = docId.indexOf(':');
            if (colon < 0) return false;
            String path = docId.substring(colon+1).replaceAll("/+$","").toLowerCase(Locale.ROOT);
            String modern = modernMedia(business).toLowerCase(Locale.ROOT);
            String legacy = legacyMedia(business).toLowerCase(Locale.ROOT);
            return path.equals(modern) || path.equals(modern+"/.statuses")
                || path.equals(legacy) || path.equals(legacy+"/.statuses")
                || path.equals(modern.substring(0,modern.lastIndexOf('/')))
                || path.equals(legacy.substring(0,legacy.lastIndexOf('/')))
                || path.equals("android/media/"+sourcePackage(business));
        } catch (Exception ignored) { return false; }
    }
    private Uri storedTree() {
        String stored = prefs.getString(currentKey(), "");
        try {
            if (stored.isEmpty()) return null;
            Uri uri = Uri.parse(stored);
            if (matchesSourceTree(uri,isBusiness)) {
                for (UriPermission permission : getContentResolver().getPersistedUriPermissions()) {
                    if (permission.isReadPermission() && uri.equals(permission.getUri())) return uri;
                }
            }
            prefs.edit().remove(currentKey()).apply();
            return null;
        } catch (Exception ignored) { return null; }
    }

    private void chooseFolder() {
        if (batchRunning || !saving.isEmpty()) { toast("انتظر انتهاء الحفظ"); return; }
        pendingFolderBusiness = isBusiness;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        String path = "primary:" + (Build.VERSION.SDK_INT >= 30 ? modernMedia(isBusiness) : legacyMedia(isBusiness));
        try {
            Uri existing = storedTree();
            Uri initial = existing != null
                ? DocumentsContract.buildDocumentUriUsingTree(existing,DocumentsContract.getTreeDocumentId(existing))
                : DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",path);
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
        } catch (Exception ignored) { }
        toast("اختر مجلد Media واضغط استخدام هذا المجلد ثم سماح");
        try { startActivityForResult(intent, REQUEST_FOLDER); }
        catch (Exception ex) { toast("منتقي الملفات غير متاح على الجهاز ده"); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if(requestCode==REQUEST_TOOL_MEDIA){int tool=pendingTool;pendingTool=-1;if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&tool>=0)runTool(tool,data.getData());return;}
        if (requestCode != REQUEST_FOLDER || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri picked = data.getData();
        boolean business = pendingFolderBusiness;
        if (!matchesSourceTree(picked,business)) {
            new android.app.AlertDialog.Builder(this).setTitle("اختار مجلد واتساب الصحيح")
                .setMessage("اختار مجلد Media أو .Statuses الخاص بالنسخة المطلوبة.\n\n"+modernMedia(business)+"\n\nللأجهزة القديمة: "+legacyMedia(business))
                .setPositiveButton("اختيار مرة أخرى",(d,w)->{ isBusiness=business; prefs.edit().putBoolean(PREF_SOURCE,business).apply(); updateButtons(); chooseFolder(); })
                .setNegativeButton("إلغاء",null).show();
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            prefs.edit().putString(folderKey(business), picked.toString()).apply();
            toast("تم الربط بنجاح"); updateButtons(); loadStatuses();
        } catch (Exception e) { toast("تعذّر حفظ إذن المجلد. اختاره من جديد."); }
    }

    private List<DocRow> listChildren(Uri tree, String parentId) throws Exception {
        Uri childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] columns = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        };
        List<DocRow> out = new ArrayList<>();
        try (Cursor cursor = getContentResolver().query(childUri, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Directory query returned null");
            int idIndex = cursor.getColumnIndexOrThrow(columns[0]);
            int nameIndex = cursor.getColumnIndexOrThrow(columns[1]);
            int mimeIndex = cursor.getColumnIndexOrThrow(columns[2]);
            int timeIndex = cursor.getColumnIndexOrThrow(columns[3]);
            int sizeIndex = cursor.getColumnIndexOrThrow(columns[4]);
            while (cursor.moveToNext()) {
                out.add(new DocRow(
                    cursor.getString(idIndex),
                    cursor.isNull(nameIndex) ? "" : cursor.getString(nameIndex),
                    cursor.isNull(mimeIndex) ? "" : cursor.getString(mimeIndex),
                    cursor.isNull(timeIndex) ? 0 : cursor.getLong(timeIndex),
                    cursor.isNull(sizeIndex) ? 0 : cursor.getLong(sizeIndex)
                ));
            }
        }
        return out;
    }

    private String findStatusesId(Uri tree, String parentId, int depth) throws Exception {
        // If the user's picker hides dot-folders, they can grant access to Media instead.
        if (parentId.endsWith("/.Statuses") || parentId.endsWith(":.Statuses")) return parentId;
        if (depth <= 0) return null;
        List<DocRow> children = listChildren(tree, parentId);
        for (DocRow row : children) {
            if (row.directory() && row.name.equalsIgnoreCase(".Statuses")) return row.id;
        }
        // Only search known WhatsApp directory names, not an entire filesystem.
        for (DocRow row : children) {
            if (!row.directory()) continue;
            if (row.name.equalsIgnoreCase("Media") || row.name.equalsIgnoreCase("WhatsApp")
                || row.name.equalsIgnoreCase("WhatsApp Business")
                || row.name.equalsIgnoreCase("com.whatsapp")
                || row.name.equalsIgnoreCase("com.whatsapp.w4b")) {
                String found = findStatusesId(tree, row.id, depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean isVideo(String mime, String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return mime.startsWith("video/") || n.endsWith(".mp4") || n.endsWith(".3gp") || n.endsWith(".mov") || n.endsWith(".mkv");
    }
    private boolean isImage(String mime, String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return mime.startsWith("image/") || n.endsWith(".jpg") || n.endsWith(".jpeg")
            || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".heic");
    }

    private void loadStatuses() {
        if (page != 0) { loadLibrary(); return; }
        final Uri tree = storedTree();
        final int currentGeneration = scanGeneration.incrementAndGet();
        final boolean sourceBusiness = isBusiness;
        allFiles.clear();
        selected.clear();
        applyFilter();
        if (tree == null) {
            folderInfo.setText(sourceInstalled() ? sourceLabel()+" موجود • يحتاج الربط" : "لم يتم اكتشاف "+sourceLabel());
            emptyText.setText(sourceInstalled() ? "اضغط ربط واتساب، ثم استخدام هذا المجلد وسماح. افتح حالة داخل واتساب أولاً إذا لم يظهر المجلد." : "ثبّت واتساب أو اختر مجلد الحالات الموجود على هاتفك.");
            updateButtons();
            return;
        }
        folderInfo.setText("⏳ جاري قراءة حالات " + (sourceBusiness ? "واتساب بيزنس" : "واتساب العادي") + "…");
        emptyText.setText("بنبحث عن الحالات المحفوظة مؤقتًا…");
        io.execute(() -> {
            final ArrayList<StatusFile> result = new ArrayList<>();
            String message = null;
            try {
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                String statusesId = findStatusesId(tree, rootId, 5);
                if (statusesId == null) {
                    message = "مش لاقيين مجلد .Statuses. افتح استوري جديدة في واتساب، أو اختار مجلد Media الصحيح.";
                } else {
                    for (DocRow entry : listChildren(tree, statusesId)) {
                        if (entry.directory()) continue;
                        boolean video = isVideo(entry.mime, entry.name);
                        boolean image = isImage(entry.mime, entry.name);
                        if (!video && !image) continue;
                        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.id);
                        result.add(new StatusFile(docUri, entry.name, entry.mime,
                            entry.modified, entry.size, video));
                    }
                    Collections.sort(result, (a,b) -> Long.compare(b.modified, a.modified));
                }
            } catch (SecurityException se) {
                message = "انتهى إذن الوصول للمجلد. اضغط «اختيار المجلد» واسمح بالوصول مرة ثانية.";
            } catch (Exception ex) {
                message = "تعذرت قراءة الحالات على هذا الجهاز. جرّب اختيار مجلد Media مباشرة.";
            }
            final String error = message;
            ui.post(() -> {
                if (currentGeneration != scanGeneration.get() || sourceBusiness != isBusiness || isFinishing() || isDestroyed()) return;
                allFiles.clear(); allFiles.addAll(result);
                folderInfo.setText(error != null ? "⚠ يحتاج مراجعة الربط" : "✓ "+sourceLabel()+" متصل");
                updateButtons();
                emptyText.setText(error != null ? error : "مفيش حالات ظاهرة حالياً.\nافتح صورة أو فيديو في استوري واتساب واضغط تحديث.");
                applyFilter();
                if(error==null && foreground){
                    int fresh=0;for(StatusFile file:result)if(seenStatuses.add(file.fingerprint()))fresh++;
                    if(fresh>0 && prefs.getBoolean("status_alerts",false))notifyNewStatuses(fresh);
                    if(prefs.getBoolean("auto_save",false) && !batchRunning && saving.isEmpty()){
                        ArrayList<StatusFile> pending=new ArrayList<>();for(StatusFile file:result)if(!wasSaved(file))pending.add(file);
                        if(!pending.isEmpty())saveBatch(pending);
                    }
                }
            });
        });
    }

    private void loadLibrary() {
        int token = scanGeneration.incrementAndGet(); int currentPage = page;
        allFiles.clear(); applyFilter();
        folderInfo.setText(page == 2 ? "المفضلة" : "الحالات المحفوظة");
        io.execute(() -> {
            ArrayList<StatusFile> files = new ArrayList<>();
            for (LocalLibrary.Entry e : library.entries(currentPage == 2))
                files.add(new StatusFile(e.uri,e.name,e.mime,e.date,e.size,e.mime.startsWith("video/")));
            ui.post(() -> {
                if(token!=scanGeneration.get()||isDestroyed()||isFinishing())return;
                allFiles.clear(); allFiles.addAll(files); emptyText.setText("لا توجد ملفات هنا بعد"); applyFilter();
            });
        });
    }
    private void manageSaved(StatusFile file) {
        new android.app.AlertDialog.Builder(this).setTitle(file.name)
            .setItems(new String[]{"المفضلة / إلغاء المفضلة","إعادة التسمية","اختيار ألبوم","معلومات الملف","إعادة المشاركة عبر واتساب","نقل إلى سلة المحذوفات"},(d,w)->{
                if(w==0){library.favorite(file.uri);loadLibrary();}
                else if(w==1){android.widget.EditText name=new android.widget.EditText(this);name.setText(file.name);
                    new android.app.AlertDialog.Builder(this).setTitle("اسم الملف").setView(name).setPositiveButton("حفظ",(a,b)->{try{library.rename(file.uri,name.getText().toString());loadLibrary();}catch(Exception ex){toast("تعذرت إعادة التسمية");}}).setNegativeButton("إلغاء",null).show();}
                else if(w==2){android.widget.EditText name=new android.widget.EditText(this);name.setHint("اسم الألبوم");name.setText(library.album(file.uri));
                    new android.app.AlertDialog.Builder(this).setTitle("الألبوم").setView(name).setPositiveButton("حفظ",(a,b)->{library.setAlbum(file.uri,name.getText().toString());applyFilter();}).setNegativeButton("إلغاء",null).show();}
                else if(w==3)fileInfo(file);
                else if(w==4)shareToWhatsApp(file);
                else new android.app.AlertDialog.Builder(this).setTitle("نقل إلى السلة؟").setMessage(Build.VERSION.SDK_INT>=30?"يمكن استعادة الملف من السلة قبل انتهاء مدة نظام أندرويد.":"على Android 10 تُخفى الحالة من مكتبة التطبيق فقط، وتظل في المعرض.")
                    .setPositiveButton("نقل",(a,b)->{try{library.trash(file.uri,true);loadLibrary();}catch(Exception ex){toast("تعذر النقل");}}).setNegativeButton("إلغاء",null).show();
            }).show();
    }
    private void notifyNewStatuses(int count){
        toast("حالات متاحة: "+count);
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
        android.app.NotificationManager manager=getSystemService(android.app.NotificationManager.class);
        if(manager==null||!manager.areNotificationsEnabled())return;
        manager.createNotificationChannel(new android.app.NotificationChannel("statuses","الحالات الجديدة",android.app.NotificationManager.IMPORTANCE_DEFAULT));
        android.app.PendingIntent pending=android.app.PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),android.app.PendingIntent.FLAG_IMMUTABLE|android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(10,new android.app.Notification.Builder(this,"statuses").setSmallIcon(R.drawable.ic_gallery)
            .setContentTitle("حالات جديدة").setContentText(count+" حالة متاحة للحفظ").setAutoCancel(true).setContentIntent(pending).build());
    }
    private void saveHaptic(){
        if(prefs.getBoolean("save_haptic",true))findViewById(R.id.root).performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
    }
    private void fileInfo(StatusFile file){
        io.execute(()->{
            String details=file.name+"\n"+String.format(Locale.US,"%.2f MB",file.size/1048576.0)+"\n"+new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.US).format(new Date(file.modified));
            try{if(file.video){MediaMetadataRetriever r=new MediaMetadataRetriever();try{r.setDataSource(this,file.uri);details+="\n"+r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)+" × "+r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)+"\n"+Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))/1000+" s";}finally{r.release();}}else{try(InputStream in=getContentResolver().openInputStream(file.uri)){BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeStream(in,null,o);details+="\n"+o.outWidth+" × "+o.outHeight;}}}catch(Exception ignored){}
            String result=details;ui.post(()->{if(!isDestroyed())settingsInfo("معلومات الملف",result);});
        });
    }
    private void shareToWhatsApp(StatusFile file){
        Intent send=new Intent(Intent.ACTION_SEND).setType(mediaType(file,extension(file))).setPackage(sourcePackage(isBusiness));
        send.putExtra(Intent.EXTRA_STREAM,file.uri);send.setClipData(ClipData.newRawUri(file.name,file.uri));send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivity(send);}catch(Exception e){shareStatus(file);}
    }
    private void applyFilter() {
        visibleFiles.clear();
        for (StatusFile f : allFiles) {
            if ((!unsavedOnly || !wasSaved(f)) && (filter == 0 || (filter == 1 && !f.video) || (filter == 2 && f.video))
                && (searchQuery.isEmpty() || f.name.toLowerCase(Locale.ROOT).contains(searchQuery.toLowerCase(Locale.ROOT)))
                && (page==0 || albumFilter.isEmpty() || albumFilter.equals(library.album(f.uri)))) visibleFiles.add(f);
        }
        visibleFiles.sort((a,b)->sortMode==1?Long.compare(a.modified,b.modified):sortMode==2?Long.compare(b.size,a.size):sortMode==3?a.name.compareToIgnoreCase(b.name):Long.compare(b.modified,a.modified));
        if (adapter != null) adapter.notifyDataSetChanged();
        if (grid != null) grid.setVisibility(visibleFiles.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        findViewById(R.id.emptyPanel).setVisibility(visibleFiles.isEmpty() ? View.VISIBLE : View.GONE);
        ((TextView)findViewById(R.id.emptyHeading)).setText(page == 1 ? "مكتبتك فارغة" : page == 2 ? "لا توجد مفضلات" : "لا توجد حالات بعد");
        Button emptyAction = findViewById(R.id.emptyAction);
        emptyAction.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        emptyAction.setText(page == 0 && storedTree() == null ? "ربط واتساب" :
                page == 0 && allFiles.isEmpty() && sourceInstalled() ? "فتح "+sourceLabel() : "تحديث الحالات");
        if (counterText != null) counterText.setText(visibleFiles.size() + " حالة");
        if(selectionButton != null) selectionButton.setText(selected.isEmpty() ? "تحديد" : "تحديد ("+selected.size()+")");
        if (saveAllButton != null) {
            boolean anyUnsaved = false;
            for (StatusFile file : visibleFiles) if (!wasSaved(file)) { anyUnsaved = true; break; }
            saveAllButton.setEnabled(!batchRunning && saving.isEmpty() && anyUnsaved);
        }
        if (visibleFiles.isEmpty() && !allFiles.isEmpty()) {
            emptyText.setText("لا توجد حالات مطابقة للفلتر الحالي.");
        }
    }

    private boolean wasSaved(StatusFile file) {
        return page != 0 || library.contains(file.fingerprint());
    }

    private void saveOne(StatusFile file) {
        if (page != 0) { manageSaved(file); return; }
        if (batchRunning) { toast("في عملية حفظ جماعي شغالة حالياً"); return; }
        if (wasSaved(file)) { toast("الحالة محفوظة بالفعل"); return; }
        if (!saving.add(file.fingerprint())) return;
        applyFilter();
        io.execute(() -> {
            String problem = null;
            try {
                synchronized (SAVE_LOCK) {
                    if (!wasSaved(file)) {
                        saveToGallery(file);
                        // Library index is committed by saveToGallery.
                    }
                }
            } catch (Exception ex) { problem = "فشل حفظ الحالة. تأكد من مساحة الهاتف وإذن المجلد."; }
            String finalProblem = problem;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                saving.remove(file.fingerprint());
                applyFilter();
                if(finalProblem==null)saveHaptic();
                toast(finalProblem == null ? "اتحفظت في المعرض ✓" : finalProblem);
            });
        });
    }

    private void saveVisible() { saveBatch(selected.isEmpty()?new ArrayList<>(visibleFiles):selection()); }
    private void saveBatch(ArrayList<StatusFile> files) {
        if (page != 0 || batchRunning || !saving.isEmpty() || files.isEmpty()) return;
        cancelBatch = false;
        cancelButton.setVisibility(View.VISIBLE);
        batchRunning = true;
        saveAllButton.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setMax(files.size());
        progressBar.setProgress(0);
        adapter.notifyDataSetChanged();
        io.execute(() -> {
            int saved = 0, skipped = 0, failed = 0;
            for (int i = 0; i < files.size() && !cancelBatch; i++) {
                StatusFile file = files.get(i);
                synchronized (SAVE_LOCK) {
                    if (wasSaved(file)) skipped++;
                    else {
                        try {
                            saveToGallery(file);
                            // Library index is committed by saveToGallery.
                            saved++;
                        } catch (Exception ex) { failed++; }
                    }
                }
                final int done = i + 1;
                ui.post(() -> { if (!isFinishing() && !isDestroyed()) progressBar.setProgress(done); });
            }
            int ok = saved, old = skipped, bad = failed;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                batchRunning = false;
                cancelButton.setVisibility(View.GONE);
                selected.clear();
                progressBar.setVisibility(View.GONE);
                applyFilter();
                if(ok>0)saveHaptic();
                toast("تم حفظ " + ok + " • موجودة قبل كده " + old + " • فشلت " + bad);
            });
        });
    }

    private String extension(StatusFile file) {
        String lower = file.name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot >= 0) {
            String ext = lower.substring(dot + 1);
            if (ext.matches("jpg|jpeg|png|webp|heic|mp4|3gp|mov|mkv")) return ext;
        }
        return file.video ? "mp4" : "jpg";
    }

    private String mediaType(StatusFile file, String ext) {
        if (file.mime != null && file.mime.startsWith(file.video ? "video/" : "image/")) return file.mime;
        switch (ext) {
            case "png": return "image/png";
            case "webp": return "image/webp";
            case "heic": return "image/heic";
            case "mp4": return "video/mp4";
            case "3gp": return "video/3gpp";
            case "mov": return "video/quicktime";
            case "mkv": return "video/x-matroska";
            default: return "image/jpeg";
        }
    }

    private void saveToGallery(StatusFile file) throws IOException {
        ContentResolver resolver = getContentResolver();
        String ext = extension(file);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        String filename = "status_" + stamp + "_" + Integer.toHexString(file.uri.toString().hashCode()) + "." + ext;
        Uri collection = file.video
            ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mediaType(file, ext));
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, (file.video ? "Movies" : "Pictures") + "/StatusKeeper");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri output = resolver.insert(collection, values);
        if (output == null) throw new IOException("MediaStore insert failed");
        boolean finished = false;
        java.security.MessageDigest digest;
        try {digest=java.security.MessageDigest.getInstance("SHA-256");}catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
        try {
            try (InputStream input = resolver.openInputStream(file.uri);
                 OutputStream target = resolver.openOutputStream(output, "w")) {
                if (input == null || target == null) throw new IOException("Cannot open source/destination");
                byte[] bytes = new byte[64 * 1024];
                int count;
                while ((count = input.read(bytes)) != -1) {target.write(bytes, 0, count);digest.update(bytes,0,count);}
                target.flush();
            }
            String hash=MediaRules.hex(digest.digest());
            if(library.linkDuplicate(file.fingerprint(),hash))return;
            ContentValues update = new ContentValues();
            update.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(output, update, null, null) <= 0) throw new IOException("Cannot publish item");
            library.record(file.fingerprint(),output,filename,mediaType(file,ext),file.size);
            library.setDigest(output,hash);
            finished = true;
        } finally {
            if (!finished) try { resolver.delete(output, null, null); } catch (Exception ignored) { }
        }
    }

    /** SAF providers may not implement thumbnail generation. Decode a safe local fallback. */
    private Bitmap getThumbnail(StatusFile file, int requestedWidth, int requestedHeight) {
        try {
            return getContentResolver().loadThumbnail(file.uri, new Size(requestedWidth, requestedHeight), null);
        } catch (Exception ignored) { }
        if (file.video) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(file.uri, "r")) {
                if (fd == null) return null;
                retriever.setDataSource(fd.getFileDescriptor());
                Bitmap frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (frame == null) return null;
                float scale = Math.min(1f, Math.min(
                    (float) requestedWidth / frame.getWidth(), (float) requestedHeight / frame.getHeight()));
                if (scale >= 1f) return frame;
                Bitmap scaled = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
                if (scaled != frame) frame.recycle();
                return scaled;
            } catch (Exception ignored) { return null; }
            finally { try { retriever.release(); } catch (Exception ignored) { } }
        }
        try (InputStream stream = getContentResolver().openInputStream(file.uri)) {
            if (stream == null) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(stream, null, options);
            int inSample = 1;
            while (options.outWidth / (inSample * 2) >= requestedWidth
                && options.outHeight / (inSample * 2) >= requestedHeight) inSample *= 2;
            options.inJustDecodeBounds = false;
            options.inSampleSize = inSample;
            try (InputStream second = getContentResolver().openInputStream(file.uri)) {
                return second == null ? null : BitmapFactory.decodeStream(second, null, options);
            }
        } catch (Exception ignored) { return null; }
    }

    private void showPreview(StatusFile file) {
        Dialog dialog = new Dialog(this);
        dialog.setContentView(R.layout.dialog_preview);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        TextView title = dialog.findViewById(R.id.previewTitle);
        title.setText(file.video ? "🎬 " + file.name : "🖼 " + file.name);
        ImageView image = dialog.findViewById(R.id.previewImage);
        VideoView video = dialog.findViewById(R.id.previewVideo);
        Button save = dialog.findViewById(R.id.previewSave);
        Button close = dialog.findViewById(R.id.previewClose);
        Button share = dialog.findViewById(R.id.previewShare);
        save.setText(page == 0 ? "حفظ" : "إدارة");
        save.setOnClickListener(v -> saveOne(file));
        title.setOnLongClickListener(v->{fileInfo(file);return true;});
        share.setOnLongClickListener(v->{shareToWhatsApp(file);return true;});
        share.setOnClickListener(v -> shareStatus(file));
        close.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (file.video) {
            image.setVisibility(View.GONE);
            video.setVisibility(View.VISIBLE);
            MediaController controls = new MediaController(this);
            controls.setAnchorView(video);
            video.setMediaController(controls);
            video.setVideoURI(file.uri);
            video.setOnPreparedListener(mp -> { mp.setLooping(false); video.start();
                title.setText(file.name+" • "+(mp.getDuration()/1000)+" ثانية");
                title.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle("سرعة التشغيل")
                    .setItems(new String[]{"0.5x","1x","1.5x","2x"}, (d,w)-> {try{mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(new float[]{.5f,1f,1.5f,2f}[w]));}catch(Exception ex){toast("السرعة غير مدعومة");}}).show());
            });
            video.setOnErrorListener((mp, what, extra) -> {
                toast("مش قادر أشغّل الفيديو على الجهاز ده");
                return true;
            });
            dialog.setOnDismissListener(d -> video.stopPlayback());
        } else {
            image.setVisibility(View.VISIBLE);
            video.setVisibility(View.GONE);
            android.view.ScaleGestureDetector zoom = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(android.view.ScaleGestureDetector detector) {
                        float scale=Math.max(1f,Math.min(4f,image.getScaleX()*detector.getScaleFactor()));
                        image.setScaleX(scale);image.setScaleY(scale);return true;
                    }
                });
            image.setOnTouchListener((v,event)->{zoom.onTouchEvent(event);return true;});
            thumbs.execute(() -> {
                Bitmap bitmap = getThumbnail(file, 1200, 1600);
                ui.post(() -> {
                    if (!dialog.isShowing() || isFinishing() || isDestroyed()) return;
                    if (bitmap != null) image.setImageBitmap(bitmap);
                    else toast("تعذرت معاينة الصورة");
                });
            });
        }
    }

    private void shareStatus(StatusFile file) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mediaType(file, extension(file)));
            send.putExtra(Intent.EXTRA_STREAM, file.uri);
            send.setClipData(ClipData.newRawUri(file.name, file.uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "مشاركة الحالة"));
        } catch (Exception e) {
            toast("تعذرت مشاركة الحالة. تأكد من إذن المجلد.");
        }
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        outState.putInt("pending_tool",pendingTool);
        outState.putInt("filter", filter);
        outState.putBoolean("unsaved", unsavedOnly);
        outState.putBoolean("pending_folder_business",pendingFolderBusiness);
        outState.putBoolean("refresh_after_whatsapp",refreshAfterWhatsApp);
        super.onSaveInstanceState(outState);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private final class StatusAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleFiles.size(); }
        @Override public Object getItem(int position) { return visibleFiles.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            View view = convert == null
                ? LayoutInflater.from(MainActivity.this).inflate(R.layout.item_status, parent, false)
                : convert;
            StatusFile file = visibleFiles.get(position);
            ImageView image = view.findViewById(R.id.thumbnail);
            int shape=prefs.getInt("gallery_shape",0);
            View thumbFrame=(View)image.getParent();
            ViewGroup.LayoutParams thumbParams=thumbFrame.getLayoutParams();
            int cols=Math.max(2,Math.min(4,prefs.getInt("grid_columns",3)));
            thumbParams.height=shape==2?settingsDp(210):shape==1?settingsDp(165):Math.max(settingsDp(70),(grid.getWidth()-settingsDp(8)*(cols-1))/cols);
            thumbFrame.setLayoutParams(thumbParams);
            TextView badge = view.findViewById(R.id.videoBadge);
            TextView name = view.findViewById(R.id.statusName);
            Button save = view.findViewById(R.id.itemSaveButton);
            badge.setVisibility(file.video ? View.VISIBLE : View.GONE);
            name.setText(file.name);
            boolean saved = wasSaved(file);
            boolean pending = saving.contains(file.fingerprint());
            save.setText(page!=0?"إدارة":saved ? "✓ محفوظ" : pending ? "جاري الحفظ…" : "↓ حفظ");
            save.setEnabled(page!=0 || (!saved && !pending && !batchRunning));
            paint(save, page == 0 && !saved && !pending);
            view.setAlpha(selected.contains(file.uri.toString()) ? 0.72f : 1f);
            image.setOnClickListener(v -> {if(selected.isEmpty())showPreview(file);else toggleSelection(file);});
            image.setOnLongClickListener(v -> {toggleSelection(file);return true;});
            save.setOnClickListener(v -> saveOne(file));
            String key = file.uri.toString() + "|" + file.modified + "|" + file.size;
            image.setTag(key);
            Bitmap bitmap = thumbnailCache.get(key);
            if (bitmap != null) image.setImageBitmap(bitmap);
            else {
                image.setImageDrawable(null);
                thumbs.execute(() -> {
                    Bitmap loaded = getThumbnail(file, 340, 340);
                    if (loaded != null) {
                        thumbnailCache.put(key, loaded);
                        Bitmap ready = loaded;
                        ui.post(() -> {
                            if (!isFinishing() && !isDestroyed() && key.equals(image.getTag())) image.setImageBitmap(ready);
                        });
                    }
                });
            }
            return view;
        }
    }

    @Override protected void onDestroy() {
        scanGeneration.incrementAndGet();
        if(editor!=null)editor.cancel();
        io.shutdown();
        thumbs.shutdownNow();
        super.onDestroy();
    }
}
