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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
    private final ExecutorService previewExecutor = Executors.newSingleThreadExecutor();
    private volatile boolean destroyed;
    private boolean recoveryQueued;
    private final ExecutorService thumbs = new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new LinkedBlockingQueue<>(48),r->{Thread t=new Thread(r,"status-thumbnail");t.setDaemon(true);return t;},new ThreadPoolExecutor.DiscardOldestPolicy());
    private final AtomicInteger scanGeneration = new AtomicInteger();
    private final ArrayList<StatusFile> allFiles = new ArrayList<>();
    private final ArrayList<StatusFile> visibleFiles = new ArrayList<>();
    private final LruCache<String, Bitmap> thumbnailCache = new LruCache<String, Bitmap>(12 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return Math.max(1, value.getByteCount() / 1024); }
    };

    private SharedPreferences prefs;
    private AdsController ads;
    private BillingController billing;
    private boolean isBusiness;
    private boolean folderPickerOpen;
    private boolean attemptedLegacy;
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
    private static final Object SAVE_LOCK = StatusWorker.SAVE_LOCK;
    private Button unsavedButton;
    private int filter = 0; // 0 all, 1 images, 2 videos
    private TextView folderInfo, counterText, emptyText;
    private GridView grid;
    private VideoView activePreviewVideo;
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
        String lang=p.getString("app_language","ar");if(!java.util.Arrays.asList("ar","en","fr","es").contains(lang))lang="ar";
        java.util.Locale locale=java.util.Locale.forLanguageTag(lang);cfg.setLocale(locale);cfg.setLayoutDirection(locale);
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        dark = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        setContentView(R.layout.activity_main);
        ads=new AdsController(this,prefs,findViewById(R.id.adHost),findViewById(R.id.adSlot),findViewById(R.id.root));
        billing=new BillingController(this,blocked->{if(ads!=null)ads.setBillingBlocked(blocked);});
        ads.setBillingBlocked(billing.blocksAds());
        library = new LocalLibrary(this);
        isBusiness = prefs.getBoolean(PREF_SOURCE, false);
        detectInstalledSources();
        pendingFolderBusiness = isBusiness;
        if (savedInstanceState != null) {
            pendingFolderBusiness = savedInstanceState.getBoolean("pending_folder_business",isBusiness);
            folderPickerOpen=savedInstanceState.getBoolean("folder_picker_open",false);
            attemptedLegacy=savedInstanceState.getBoolean("attempted_legacy",false);
            refreshAfterWhatsApp = savedInstanceState.getBoolean("refresh_after_whatsapp",false);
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
        findViewById(R.id.settingsTab).setOnClickListener(v -> settingsMenu());
        root.setBackgroundColor(getColor(R.color.screen));
        int bars = dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(bars);
        grid.setNumColumns(prefs.getInt("gallery_shape",0)==2?1:Math.max(2, Math.min(4, prefs.getInt("grid_columns", 3))));
        progressBar.setProgressTintList(ColorStateList.valueOf(accentColor()));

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
        StatusWorker.schedule(this);
        if(savedInstanceState==null){
            if(!prefs.getBoolean("onboarding_done",false)) showOnboarding();
            else if(storedTree()==null && sourceInstalled() && !prefs.getBoolean("guided_link_v21",false)){
                prefs.edit().putBoolean("guided_link_v21",true).apply();
                findViewById(R.id.root).post(()->{if(!isFinishing()&&!isDestroyed()&&storedTree()==null) startGuidedLink();});
            }
        }
    }

    private void showOnboarding(){
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_000))
            .setMessage(getString(R.string.ui_001))
            .setPositiveButton(getString(R.string.link_start),(d,w)->{
                prefs.edit().putBoolean("onboarding_done",true).putBoolean("guided_link_v21",true).apply();
                if(storedTree()==null && (personalInstalled||businessInstalled))startGuidedLink();
            }).setNegativeButton(getString(R.string.link_later),(d,w)->prefs.edit().putBoolean("onboarding_done",true).putBoolean("guided_link_v21",true).apply()).show();
    }
    @Override protected void onPause(){foreground=false;if(activePreviewVideo!=null&&activePreviewVideo.isPlaying())activePreviewVideo.pause();if(ads!=null)ads.pause();super.onPause();}
    @Override protected void onResume() {
        super.onResume(); foreground=true;
        if(billing!=null)billing.resume();
        refreshPremiumLabel();
        if(ads!=null){ads.resume();updateAds();}
        if(!recoveryQueued){recoveryQueued=true;io.execute(()->{try{StatusWorker.recover(this,library,()->destroyed);}catch(Exception ignored){}});}
        if (initialResume) { initialResume = false; return; }
        if (prefs != null && !batchRunning && saving.isEmpty()) {
            boolean previousSource = isBusiness;
            detectInstalledSources(); updateButtons();
            if (refreshAfterWhatsApp || previousSource != isBusiness || prefs.getBoolean("auto_refresh",true)) {
                refreshAfterWhatsApp = false; loadStatuses();
            }
        }
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(ads!=null){ads.focus(hasFocus);updateAds();}
    }
    private void updateAds(){
        if(ads!=null)ads.setContentEligible(page==0&&!visibleFiles.isEmpty()&&selected.isEmpty()&&!batchRunning&&saving.isEmpty()&&!folderPickerOpen&&prefs.getBoolean("onboarding_done",false));
    }
    private void setPage(int next) {
        if (batchRunning || !saving.isEmpty()) { toast(getString(R.string.ui_003)); return; }
        page = next; selected.clear(); unsavedOnly = false; albumFilter=""; searchQuery="";
        findViewById(R.id.sourceControls).setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        findViewById(R.id.connectControls).setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        unsavedButton.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        saveAllButton.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        updateButtons(); loadStatuses();
    }
    private void searchMenu(){
        android.widget.EditText input=new android.widget.EditText(this);input.setSingleLine(true);input.setHint(getString(R.string.ui_004));input.setText(searchQuery);
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_005)).setView(input).setPositiveButton(getString(R.string.ui_005),(d,w)->{searchQuery=input.getText().toString().trim();applyFilter();})
            .setNeutralButton(getString(R.string.ui_006),(d,w)->{searchQuery="";applyFilter();}).setNegativeButton(getString(R.string.ui_007),null).show();
    }
    private void sortMenu(){
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_008)).setSingleChoiceItems(new String[]{getString(R.string.ui_009),getString(R.string.ui_010),getString(R.string.ui_011),getString(R.string.ui_012)},sortMode,(d,w)->{sortMode=w;d.dismiss();applyFilter();}).setNegativeButton(getString(R.string.ui_007),null).show();
    }
    private void albumsMenu(){
        ArrayList<String> names=library.albums();names.add(0,getString(R.string.ui_013));
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_014)).setItems(names.toArray(new String[0]),(d,w)->{albumFilter=w==0?"":names.get(w);applyFilter();}).show();
    }
    private void runLibraryMutation(Uri uri,int action,int success,int error){
        if(batchRunning||!saving.isEmpty()||destroyed)return;
        String key="mutation:"+uri;saving.add(key);applyFilter();
        io.execute(()->{
            boolean ok=false;
            try{if(action==2)library.delete(uri);else library.trash(uri,action==1);ok=true;}catch(Exception ignored){}
            boolean result=ok;
            ui.post(()->{
                if(destroyed||isFinishing())return;
                saving.remove(key);
                if(!result)toast(getString(error));
                else if(success!=0)toast(getString(success));
                loadStatuses();
            });
        });
    }
    private void trashMenu(){
        ArrayList<LocalLibrary.Entry> rows=library.trashed();
        if(rows.isEmpty()){toast(getString(R.string.ui_015));return;}
        String[] names=new String[rows.size()];for(int i=0;i<rows.size();i++)names[i]=rows.get(i).name;
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_016)).setItems(names,(d,w)->{
            LocalLibrary.Entry e=rows.get(w);
            new android.app.AlertDialog.Builder(this).setTitle(e.name).setItems(new String[]{getString(R.string.ui_017),getString(R.string.ui_018)},(a,b)->{
                if(b==0)runLibraryMutation(e.uri,0,R.string.ui_019,R.string.ui_020);
                else new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_021)).setPositiveButton(getString(R.string.ui_022),(x,y)->runLibraryMutation(e.uri,2,R.string.ui_023,R.string.ui_024)).setNegativeButton(getString(R.string.ui_007),null).show();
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
        new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_025))
            .setItems(new String[]{getString(R.string.ui_026), getString(R.string.ui_027), getString(R.string.ui_028), getString(R.string.ui_029)}, (d, which) -> {
                if (which == 0) { for (StatusFile f : visibleFiles) selected.add(f.uri.toString()); applyFilter(); }
                else if (which == 1) { selected.clear(); applyFilter(); }
                else if (which == 2 && page == 0) offerBatch(selection());
                else if (which == 3) shareMany(selection());
            }).show();
    }
    private void shareMany(ArrayList<StatusFile> files) {
        if (files.isEmpty()) { toast(getString(R.string.ui_030)); return; }
        ArrayList<Uri> uris = new ArrayList<>();
        for (StatusFile f : files) uris.add(f.uri);
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*");
        intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData clip = ClipData.newRawUri("StatusSaveKit", uris.get(0));
        for (int i=1; i<uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
        intent.setClipData(clip); intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(intent, getString(R.string.ui_031))); }
        catch (Exception ex) { toast(getString(R.string.ui_032)); }
    }
    private MediaEditor editor;

    private void exportPreviewVideo(Uri uri,boolean audio,long start,long end){
        if(!PremiumAccess.require(this,audio?PremiumPolicy.Feature.AUDIO_EXPORT:PremiumPolicy.Feature.VIDEO_TRIM))return;
        if(editor!=null){toast(getString(R.string.ui_072));return;}
        editor=new MediaEditor(this,library);
        editor.export(uri,audio,start,end,()->{
            editor=null;
            if(!isDestroyed()&&!isFinishing()&&!isChangingConfigurations()&&page!=0)loadStatuses();
        });
    }

    private String previewTime(int ms){
        return String.format(Locale.ROOT,"%02d:%02d.%01d",ms/60000,(ms/1000)%60,(ms%1000)/100);
    }

    private void setupVideoTools(Dialog dialog,StatusFile file,VideoView video){
        Button trim=dialog.findViewById(R.id.previewTrim);
        Button audio=dialog.findViewById(R.id.previewAudio);
        LinearLayout panel=dialog.findViewById(R.id.trimPanel);
        android.widget.SeekBar start=dialog.findViewById(R.id.trimStart);
        android.widget.SeekBar end=dialog.findViewById(R.id.trimEnd);
        TextView startLabel=dialog.findViewById(R.id.trimStartLabel);
        TextView endLabel=dialog.findViewById(R.id.trimEndLabel);
        TextView lengthLabel=dialog.findViewById(R.id.trimLength);
        Button apply=dialog.findViewById(R.id.trimSave);
        Runnable labels=()->{
            startLabel.setText(getString(R.string.preview_start)+" "+previewTime(start.getProgress()));
            endLabel.setText(getString(R.string.preview_end)+" "+previewTime(end.getProgress()));
            lengthLabel.setText(getString(R.string.preview_duration)+" "+previewTime(Math.max(0,end.getProgress()-start.getProgress())));
        };
        trim.setVisibility(View.VISIBLE);audio.setVisibility(View.VISIBLE);
        trim.setText(PremiumAccess.mark(this,trim.getText().toString(),PremiumPolicy.Feature.VIDEO_TRIM));
        audio.setText(PremiumAccess.mark(this,audio.getText().toString(),PremiumPolicy.Feature.AUDIO_EXPORT));
        trim.setOnClickListener(v->{
            if(!PremiumAccess.require(this,PremiumPolicy.Feature.VIDEO_TRIM))return;
            if(panel.getVisibility()==View.VISIBLE){panel.setVisibility(View.GONE);return;}
            int duration=video.getDuration();
            if(duration<=0){toast(getString(R.string.ui_244));return;}
            video.pause();start.setMax(duration);end.setMax(duration);
            start.setProgress(0);end.setProgress(duration);labels.run();
            panel.setVisibility(View.VISIBLE);
        });
        android.widget.SeekBar.OnSeekBarChangeListener listener=new android.widget.SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean fromUser){
                if(fromUser){
                    if(bar==start && progress>=end.getProgress())start.setProgress(Math.max(0,end.getProgress()-1));
                    if(bar==end && progress<=start.getProgress())end.setProgress(Math.min(end.getMax(),start.getProgress()+1));
                }
                labels.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar){video.pause();}
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar){video.seekTo(Math.max(0,Math.min(bar.getProgress(),video.getDuration()-1)));}
        };
        start.setOnSeekBarChangeListener(listener);end.setOnSeekBarChangeListener(listener);
        apply.setOnClickListener(v->{
            int from=start.getProgress(),to=end.getProgress();
            if(to<=from){toast(getString(R.string.ui_056));return;}
            video.pause();exportPreviewVideo(file.uri,false,from,to);
        });
        audio.setOnClickListener(v->{
            if(!PremiumAccess.require(this,PremiumPolicy.Feature.AUDIO_EXPORT))return;
            video.pause();
            new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_041))
                .setMessage(getString(R.string.preview_audio_notice))
                .setPositiveButton(getString(R.string.ui_063),(d,w)->exportPreviewVideo(file.uri,true,0,0))
                .setNegativeButton(getString(R.string.ui_007),null).show();
        });
    }

    private void setupImageTools(Dialog dialog,StatusFile file,ImageView image){
        Button edit=dialog.findViewById(R.id.previewEdit);
        LinearLayout panel=dialog.findViewById(R.id.imageEditPanel);
        Button rotate=dialog.findViewById(R.id.imageRotate),crop=dialog.findViewById(R.id.imageCrop),
            resize=dialog.findViewById(R.id.imageResize),save=dialog.findViewById(R.id.imageSave),
            reset=dialog.findViewById(R.id.imageReset);
        Bitmap[] original={null},working={null};
        boolean[] loading={false},savingCopy={false};
        Runnable refresh=()->{
            boolean ready=working[0]!=null&&!loading[0]&&!savingCopy[0];
            rotate.setEnabled(ready);crop.setEnabled(ready);resize.setEnabled(ready);save.setEnabled(ready&&working[0]!=original[0]);reset.setEnabled(ready);
            if(working[0]!=null&&dialog.isShowing()){
                image.setTag(Boolean.TRUE);image.setScaleX(1f);image.setScaleY(1f);image.setImageBitmap(working[0]);
            }
        };
        edit.setVisibility(View.VISIBLE);
        edit.setOnClickListener(v->{
            if(panel.getVisibility()==View.VISIBLE){panel.setVisibility(View.GONE);return;}
            panel.setVisibility(View.VISIBLE);
            if(original[0]!=null||loading[0]){refresh.run();return;}
            loading[0]=true;refresh.run();
            thumbs.execute(()->{
                Bitmap decoded=null;
                try{decoded=MediaEditor.decode(this,file.uri);}catch(Exception ignored){}
                Bitmap result=decoded;
                ui.post(()->{
                    if(!dialog.isShowing()||isDestroyed()){if(result!=null)result.recycle();return;}
                    loading[0]=false;
                    if(result==null){panel.setVisibility(View.GONE);toast(getString(R.string.ui_071));return;}
                    original[0]=result;working[0]=result;refresh.run();
                });
            });
        });
        rotate.setOnClickListener(v->{
            if(working[0]==null)return;
            try{Bitmap src=working[0];android.graphics.Matrix matrix=new android.graphics.Matrix();matrix.postRotate(90);
                working[0]=Bitmap.createBitmap(src,0,0,src.getWidth(),src.getHeight(),matrix,true);refresh.run();
            }catch(Exception e){toast(getString(R.string.ui_071));}
        });
        crop.setOnClickListener(v->{
            if(working[0]==null)return;
            try{Bitmap src=working[0];int n=Math.min(src.getWidth(),src.getHeight());
                working[0]=Bitmap.createBitmap(src,(src.getWidth()-n)/2,(src.getHeight()-n)/2,n,n);refresh.run();
            }catch(Exception e){toast(getString(R.string.ui_071));}
        });
        resize.setOnClickListener(v->new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_065))
            .setItems(new String[]{"720 px","1080 px","1600 px"},(d,w)->{
                if(working[0]==null)return;
                try{Bitmap src=working[0];float ratio=Math.min(1f,(float)new int[]{720,1080,1600}[w]/Math.max(src.getWidth(),src.getHeight()));
                    working[0]=Bitmap.createScaledBitmap(src,Math.max(1,Math.round(src.getWidth()*ratio)),Math.max(1,Math.round(src.getHeight()*ratio)),true);refresh.run();
                }catch(Exception e){toast(getString(R.string.ui_071));}
            }).setNegativeButton(getString(R.string.ui_007),null).show());
        reset.setOnClickListener(v->{working[0]=original[0];refresh.run();});
        save.setOnClickListener(v->{
            Bitmap snapshot=working[0];if(snapshot==null||savingCopy[0])return;
            savingCopy[0]=true;refresh.run();
            io.execute(()->{
                boolean ok=false;try{library.saveBitmap(snapshot);ok=true;}catch(Exception ignored){}
                boolean success=ok;
                ui.post(()->{
                    savingCopy[0]=false;
                    if(isDestroyed()||isFinishing())return;
                    toast(getString(success?R.string.ui_069:R.string.ui_071));
                    if(dialog.isShowing())refresh.run();
                    if(success&&page!=0)loadStatuses();
                });
            });
        });
        refresh.run();
    }

    private String[] accentNames(){return new String[]{getString(R.string.ui_080), getString(R.string.ui_081), getString(R.string.ui_082), getString(R.string.ui_083), getString(R.string.ui_084)};}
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
        new android.app.AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(getString(R.string.ui_085),null).show();
    }
    private void settingsChoice(Dialog screen,String title,String[] choices,int current,String key,int offset) {
        new android.app.AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(choices,current,(d,which)->{
            d.dismiss(); screen.dismiss(); prefs.edit().putInt(key,which+offset).apply(); recreate();
        }).setNegativeButton(getString(R.string.ui_007),null).show();
    }
    private void settingsMenu() {
        if (batchRunning || !saving.isEmpty()) { toast(getString(R.string.ui_003)); return; }
        Dialog screen = new Dialog(this, dark ? R.style.AppThemeDark : R.style.AppTheme);
        LinearLayout shell = new LinearLayout(this); shell.setOrientation(LinearLayout.VERTICAL); shell.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);
        shell.setBackgroundColor(getColor(R.color.screen)); shell.setPadding(settingsDp(16),settingsDp(12),settingsDp(16),settingsDp(8));
        if (Build.VERSION.SDK_INT >= 35) {
            shell.setOnApplyWindowInsetsListener((v,insets)->{ Insets b=insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(settingsDp(16)+b.left,settingsDp(12)+b.top,settingsDp(16)+b.right,settingsDp(8)+b.bottom); return insets; });
        }
        LinearLayout toolbar = new LinearLayout(this); toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title=settingsText(getString(R.string.ui_086),24,true,getColor(R.color.ink)); toolbar.addView(title,new LinearLayout.LayoutParams(0,settingsDp(50),1));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button close = new Button(new android.view.ContextThemeWrapper(this,R.style.FlatButton));
        close.setText(getString(R.string.ui_087)); close.setOnClickListener(v->screen.dismiss()); paint(close,false); toolbar.addView(close,new LinearLayout.LayoutParams(settingsDp(80),settingsDp(44)));
        shell.addView(toolbar);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this); scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout host=new LinearLayout(this); host.setOrientation(LinearLayout.VERTICAL); scroll.addView(host);
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        int appearance=Math.max(0,Math.min(2,prefs.getInt("appearance",0)));
        String[] appearances={getString(R.string.ui_088),getString(R.string.ui_089),getString(R.string.ui_090)};
        int currentAccent=Math.max(0,Math.min(ACCENTS.length-1,prefs.getInt("accent",0)));
        LinearLayout group=settingsGroup(host,getString(R.string.ui_091));
        String[] codes={"ar","en","fr","es"}, languages={"العربية","English","Français","Español"};
        int langIndex=Math.max(0,java.util.Arrays.asList(codes).indexOf(prefs.getString("app_language","ar")));
        settingsRow(group,R.drawable.ic_info,getString(R.string.ui_language),languages[langIndex],()->new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.ui_language)).setSingleChoiceItems(languages,langIndex,(d,w)->{d.dismiss();screen.dismiss();prefs.edit().putString("app_language",codes[w]).apply();recreate();}).setNegativeButton(getString(R.string.ui_007),null).show());
        settingsRow(group,R.drawable.ic_palette,getString(R.string.ui_092),accentNames()[currentAccent],()->settingsChoice(screen,getString(R.string.ui_092),accentNames(),currentAccent,"accent",0));
        settingsRow(group,R.drawable.ic_moon,getString(R.string.ui_093),appearances[appearance],()->settingsChoice(screen,getString(R.string.ui_093),appearances,appearance,"appearance",0));
        int shape=Math.max(0,Math.min(2,prefs.getInt("gallery_shape",0)));
        String[] shapes={getString(R.string.ui_094),getString(R.string.ui_095),getString(R.string.ui_096)};
        settingsRow(group,R.drawable.ic_gallery,getString(R.string.ui_097),shapes[shape],()->settingsChoice(screen,getString(R.string.ui_097),shapes,shape,"gallery_shape",0));
        int cols=Math.max(2,Math.min(4,prefs.getInt("grid_columns",3)));
        settingsRow(group,R.drawable.ic_tools,getString(R.string.ui_098),cols+getString(R.string.ui_099),()->settingsChoice(screen,getString(R.string.ui_100),new String[]{getString(R.string.ui_101),getString(R.string.ui_102),getString(R.string.ui_103)},cols-2,"grid_columns",2));
        group=settingsGroup(host,getString(R.string.ui_104));
        boolean background=prefs.getBoolean("background_scan",false);
        settingsRow(group,R.drawable.ic_refresh,getString(R.string.ui_105),background?getString(R.string.ui_106):getString(R.string.ui_107),()->{
            if(background){prefs.edit().putBoolean("background_scan",false).apply();StatusWorker.schedule(this);screen.dismiss();settingsMenu();}
            else new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_108))
                .setMessage(getString(R.string.ui_109))
                .setPositiveButton(getString(R.string.ui_110),(d,w)->{prefs.edit().putBoolean("background_scan",true).apply();StatusWorker.schedule(this);screen.dismiss();settingsMenu();})
                .setNegativeButton(getString(R.string.ui_007),null).show();
        });
        boolean autoSave=prefs.getBoolean("auto_save",false);
        settingsRow(group,R.drawable.ic_folder,PremiumAccess.mark(this,getString(R.string.ui_111),PremiumPolicy.Feature.AUTO_SAVE),autoSave?getString(R.string.ui_112):getString(R.string.ui_107),()->{
            if(autoSave){prefs.edit().putBoolean("auto_save",false).apply();screen.dismiss();settingsMenu();}
            else if(!PremiumAccess.require(this,PremiumPolicy.Feature.AUTO_SAVE))return;
            else new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_113))
                .setMessage(getString(R.string.ui_114))
                .setPositiveButton(getString(R.string.ui_110),(d,w)->{if(!PremiumAccess.require(this,PremiumPolicy.Feature.AUTO_SAVE))return;prefs.edit().putBoolean("auto_save",true).apply();screen.dismiss();loadStatuses();})
                .setNegativeButton(getString(R.string.ui_007),null).show();
        });
        boolean alerts=prefs.getBoolean("status_alerts",false);
        boolean haptic=prefs.getBoolean("save_haptic",true);
        settingsRow(group,R.drawable.ic_info,getString(R.string.ui_115),haptic?getString(R.string.ui_116):getString(R.string.ui_107),()->{prefs.edit().putBoolean("save_haptic",!haptic).apply();screen.dismiss();settingsMenu();});
        settingsRow(group,R.drawable.ic_info,getString(R.string.ui_117),alerts?getString(R.string.ui_118):getString(R.string.ui_107),()->{
            prefs.edit().putBoolean("status_alerts",!alerts).apply();
            if(!alerts && Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},1100);
            screen.dismiss();settingsMenu();
        });
        settingsRow(group,R.drawable.ic_storage,getString(R.string.ui_016),getString(R.string.ui_119),()->{screen.dismiss();trashMenu();});
        settingsRow(group,R.drawable.ic_gallery,getString(R.string.ui_120),getString(R.string.ui_121),()->{long bytes=0;ArrayList<LocalLibrary.Entry> rows=library.entries(false);for(LocalLibrary.Entry e:rows)bytes+=e.size;settingsInfo(getString(R.string.ui_122),rows.size()+getString(R.string.ui_123)+String.format(Locale.US,"%.2f MB",bytes/1048576.0));});
        settingsRow(group,R.drawable.ic_info,getString(R.string.ui_124),getString(R.string.ui_125),()->{screen.dismiss();showOnboarding();});
        settingsRow(group,R.drawable.ic_folder,getString(R.string.ui_126),"Pictures/StatusKeeper · Movies/StatusKeeper",()->settingsInfo(getString(R.string.ui_126),getString(R.string.ui_127)));
        boolean auto=prefs.getBoolean("auto_refresh",true);
        settingsRow(group,R.drawable.ic_refresh,getString(R.string.ui_128),auto?getString(R.string.ui_116):getString(R.string.ui_107),()->{
            prefs.edit().putBoolean("auto_refresh",!auto).apply(); screen.dismiss(); settingsMenu();
        });
        settingsRow(group,R.drawable.ic_storage,getString(R.string.ui_129),String.format(Locale.US,"%.1f MB",thumbnailCache.size()/1024.0),()->{
            thumbnailCache.evictAll(); adapter.notifyDataSetChanged(); toast(getString(R.string.ui_130)); screen.dismiss(); settingsMenu();
        });
        group=settingsGroup(host,getString(R.string.ui_131));
        settingsRow(group,R.drawable.ic_shield,getString(R.string.ui_132),getString(R.string.ui_133),()->{screen.dismiss();startActivity(new Intent(this,VaultActivity.class));});
        settingsRow(group,R.drawable.ic_shield,getString(R.string.ui_134),getString(R.string.ui_135),()->settingsInfo(getString(R.string.ui_134),getString(R.string.ui_136)));
        if(BuildConfig.DEBUG){
            group=settingsGroup(host,getString(R.string.premium_title));
            settingsRow(group,R.drawable.ic_shield,getString(R.string.premium_options),getString(R.string.premium_preview_short),()->{screen.dismiss();PremiumAccess.show(this,()->{refreshPremiumLabel();settingsMenu();});});
        }
        group=settingsGroup(host,getString(R.string.ads_group));
        if(ads.available()){
            boolean enabled=ads.enabled();
            settingsRow(group,R.drawable.ic_info,getString(R.string.ads_toggle),getString(enabled?R.string.ads_on:R.string.ads_off),()->{
                if(enabled){ads.setEnabled(false);screen.dismiss();settingsMenu();}
                else new android.app.AlertDialog.Builder(this).setTitle(R.string.ads_toggle).setMessage(R.string.ads_notice)
                    .setPositiveButton(R.string.ads_enable,(d,w)->{ads.setEnabled(true);screen.dismiss();updateAds();})
                    .setNegativeButton(getString(R.string.ui_007),null).show();
            });
            settingsRow(group,R.drawable.ic_shield,getString(R.string.ads_privacy),getString(R.string.ads_privacy_hint),()->{screen.dismiss();ads.privacyOptions();});
        }else settingsRow(group,R.drawable.ic_info,getString(R.string.ads_toggle),getString(R.string.ads_release_off),()->settingsInfo(getString(R.string.ads_toggle),getString(R.string.ads_release_off)));
        settingsRow(group,R.drawable.ic_shield,getString(R.string.ads_policy_title),getString(R.string.ads_policy_hint),()->settingsInfo(getString(R.string.ads_policy_title),getString(R.string.ads_notice)));
        settingsRow(group,R.drawable.ic_shield,getString(R.string.ads_remove),getString(billing!=null&&billing.owned()?R.string.billing_owned:R.string.billing_one_time),()->{screen.dismiss();billing.show();});
        group=settingsGroup(host,getString(R.string.ui_137));
        settingsRow(group,R.drawable.ic_share,getString(R.string.ui_138),getString(R.string.ui_139),()->{
            Intent share=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"StatusSaveKit — https://play.google.com/store/apps/details?id="+getPackageName()); startActivity(Intent.createChooser(share,getString(R.string.ui_138)));
        });
        settingsRow(group,R.drawable.ic_info,getString(R.string.ui_140),getString(R.string.ui_141),()->settingsInfo("StatusSaveKit V3.0.1",getString(R.string.ui_142)));
        screen.setContentView(shell); screen.show();
        Window win=screen.getWindow(); if(win!=null){win.setLayout(-1,-1); win.setBackgroundDrawable(new ColorDrawable(getColor(R.color.screen))); win.getDecorView().setSystemUiVisibility(dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);}
        shell.requestApplyInsets();
    }
    private void switchSource(boolean business) {
        if(batchRunning||!saving.isEmpty()||folderPickerOpen){toast(getString(R.string.ui_003));return;}
        if (isBusiness == business) {if(storedTree()==null && sourceInstalled())chooseFolder();return;}
        isBusiness = business;
        prefs.edit().putBoolean(PREF_SOURCE, business).apply();
        updateButtons();
        loadStatuses();
        if(storedTree()==null && sourceInstalled())chooseFolder();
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
        updateAds();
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
        connect.setText(storedTree() == null ? getString(R.string.ui_143) : getString(R.string.ui_144));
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
        paint(findViewById(R.id.settingsTab), false);
        ((TextView)findViewById(R.id.pageTitle)).setText(page == 0 ? getString(R.string.ui_145) : page == 1 ? getString(R.string.ui_146) : getString(R.string.ui_147));
    }

    private static String sourcePackage(boolean business) { return business ? "com.whatsapp.w4b" : "com.whatsapp"; }
    private String sourceLabel() { return isBusiness ? getString(R.string.ui_148) : getString(R.string.ui_149); }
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
            if (launch == null) { toast(getString(R.string.ui_150)+sourceLabel()+getString(R.string.ui_151)); return; }
            refreshAfterWhatsApp = true; startActivity(launch);
        } catch (Exception e) { refreshAfterWhatsApp = false; toast(getString(R.string.ui_152)+sourceLabel()); }
    }
    private String currentKey() { return folderKey(isBusiness); }
    private static String folderKey(boolean business) { return business ? KEY_BUSINESS : KEY_PERSONAL; }
    private static String modernMedia(boolean business) {
        return "Android/media/" + sourcePackage(business) + "/" + (business ? "WhatsApp Business" : "WhatsApp") + "/Media";
    }
    private static String legacyMedia(boolean business) { return (business ? "WhatsApp Business" : "WhatsApp") + "/Media"; }
    // Only accept the requested source's folders; never scan a generic storage root.
    static boolean matchesSourceTree(Uri uri, boolean business) {
        try {
            if (!DocumentsContract.isTreeUri(uri)) return false;
            String docId = DocumentsContract.getTreeDocumentId(uri);
            return MediaRules.matchesDocumentId(docId,business);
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

    private void startGuidedLink(){
        if(folderPickerOpen||storedTree()!=null)return;
        if(personalInstalled&&businessInstalled){
            new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.link_select_source))
                .setItems(new String[]{getString(R.string.ui_149),getString(R.string.ui_148)},(d,w)->{
                    isBusiness=w==1;prefs.edit().putBoolean(PREF_SOURCE,isBusiness).apply();updateButtons();loadStatuses();chooseFolder();
                }).setNegativeButton(getString(R.string.link_later),null).show();
        }else if(sourceInstalled())chooseFolder();
    }
    private void chooseFolder(){chooseFolder(false);}
    private void chooseFolder(boolean legacy) {
        if (batchRunning || !saving.isEmpty() || folderPickerOpen) { toast(getString(R.string.ui_003)); return; }
        attemptedLegacy=legacy;
        pendingFolderBusiness = isBusiness;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        String path = "primary:" + (legacy ? legacyMedia(isBusiness) : modernMedia(isBusiness));
        try {
            Uri existing = legacy?null:storedTree();
            Uri initial = existing != null
                ? DocumentsContract.buildDocumentUri(existing.getAuthority(),DocumentsContract.getTreeDocumentId(existing))
                : DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",path);
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
        } catch (Exception ignored) { }
        toast(getString(R.string.ui_153));
        try { folderPickerOpen=true;startActivityForResult(intent, REQUEST_FOLDER); }
        catch (Exception ex) {folderPickerOpen=false;toast(getString(R.string.ui_154)); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if(requestCode!=REQUEST_FOLDER)return;
        folderPickerOpen=false;
        if(resultCode!=RESULT_OK || data==null || data.getData()==null)return;
        Uri picked = data.getData();
        boolean business = pendingFolderBusiness;
        if (!matchesSourceTree(picked,business)) {
            new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_155))
                .setMessage(getString(R.string.ui_156)+modernMedia(business)+getString(R.string.ui_157)+legacyMedia(business))
                .setPositiveButton(getString(R.string.ui_158),(d,w)->{ isBusiness=business; prefs.edit().putBoolean(PREF_SOURCE,business).apply(); updateButtons(); chooseFolder(false); })
                .setNeutralButton(getString(R.string.link_legacy),(d,w)->{isBusiness=business;prefs.edit().putBoolean(PREF_SOURCE,business).apply();updateButtons();chooseFolder(true);})
                .setNegativeButton(getString(R.string.ui_007),null).show();
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            prefs.edit().putString(folderKey(business), picked.toString()).apply();
            toast(getString(R.string.ui_159)); updateButtons(); loadStatuses();
        } catch (Exception e) { toast(getString(R.string.ui_160)); }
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
            folderInfo.setText(sourceInstalled() ? sourceLabel()+getString(R.string.ui_161) : getString(R.string.ui_162)+sourceLabel());
            emptyText.setText(sourceInstalled() ? getString(R.string.ui_163) : getString(R.string.ui_164));
            updateButtons();
            return;
        }
        folderInfo.setText(getString(R.string.ui_165) + (sourceBusiness ? getString(R.string.ui_148) : getString(R.string.ui_166)) + "…");
        emptyText.setText(getString(R.string.ui_167));
        io.execute(() -> {
            if(destroyed||currentGeneration!=scanGeneration.get())return;
            final ArrayList<StatusFile> result = new ArrayList<>();
            String message = null;
            try {
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                String statusesId = findStatusesId(tree, rootId, 5);
                if (statusesId == null) {
                    message = getString(R.string.ui_168);
                } else {
                    for (DocRow entry : listChildren(tree, statusesId)) {
                        if(destroyed||currentGeneration!=scanGeneration.get())return;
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
                message = getString(R.string.ui_169);
            } catch (Exception ex) {
                message = getString(R.string.ui_170);
            }
            final String error = message;
            ui.post(() -> {
                if (currentGeneration != scanGeneration.get() || sourceBusiness != isBusiness || isFinishing() || isDestroyed()) return;
                allFiles.clear(); allFiles.addAll(result);
                folderInfo.setText(error != null ? getString(R.string.ui_171) : "✓ "+sourceLabel()+getString(R.string.ui_172));
                updateButtons();
                emptyText.setText(error != null ? error : getString(R.string.ui_173));
                applyFilter();
                if(error==null && foreground){
                    ArrayList<String> fingerprints=new ArrayList<>();for(StatusFile file:result)fingerprints.add(file.fingerprint());
                    int fresh=StatusWorker.newCount(prefs,sourceBusiness,fingerprints);
                    if(fresh>0 && prefs.getBoolean("status_alerts",false))notifyNewStatuses(fresh);
                    if(PremiumAccess.allowed(this,PremiumPolicy.Feature.AUTO_SAVE) && prefs.getBoolean("auto_save",false) && !batchRunning && saving.isEmpty()){
                        ArrayList<StatusFile> pending=new ArrayList<>();for(StatusFile file:result)if(!wasSaved(file))pending.add(file);
                        if(!pending.isEmpty())saveBatch(pending,false,true);
                    }
                }
            });
        });
    }

    private void loadLibrary() {
        int token = scanGeneration.incrementAndGet(); int currentPage = page;
        allFiles.clear(); applyFilter();
        folderInfo.setText(page == 2 ? getString(R.string.ui_147) : getString(R.string.ui_174));
        io.execute(() -> {
            ArrayList<StatusFile> files = new ArrayList<>();
            for (LocalLibrary.Entry e : library.entries(currentPage == 2))
                files.add(new StatusFile(e.uri,e.name,e.mime,e.date,e.size,e.mime.startsWith("video/")));
            ui.post(() -> {
                if(token!=scanGeneration.get()||isDestroyed()||isFinishing())return;
                allFiles.clear(); allFiles.addAll(files); emptyText.setText(getString(R.string.ui_175)); applyFilter();
            });
        });
    }
    private void manageSaved(StatusFile file) {
        new android.app.AlertDialog.Builder(this).setTitle(file.name)
            .setItems(new String[]{getString(R.string.ui_176),getString(R.string.ui_177),getString(R.string.ui_178),getString(R.string.ui_179),getString(R.string.ui_180),getString(R.string.ui_181)},(d,w)->{
                if(w==0){library.favorite(file.uri);loadLibrary();}
                else if(w==1){android.widget.EditText name=new android.widget.EditText(this);name.setText(file.name);
                    new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_004)).setView(name).setPositiveButton(getString(R.string.ui_055),(a,b)->{try{library.rename(file.uri,name.getText().toString());loadLibrary();}catch(Exception ex){toast(getString(R.string.ui_182));}}).setNegativeButton(getString(R.string.ui_007),null).show();}
                else if(w==2){android.widget.EditText name=new android.widget.EditText(this);name.setHint(getString(R.string.ui_183));name.setText(library.album(file.uri));
                    new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_184)).setView(name).setPositiveButton(getString(R.string.ui_055),(a,b)->{library.setAlbum(file.uri,name.getText().toString());applyFilter();}).setNegativeButton(getString(R.string.ui_007),null).show();}
                else if(w==3)fileInfo(file);
                else if(w==4)shareToWhatsApp(file);
                else new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_185)).setMessage(Build.VERSION.SDK_INT>=30?getString(R.string.ui_186):getString(R.string.ui_187))
                    .setPositiveButton(getString(R.string.ui_188),(a,b)->runLibraryMutation(file.uri,1,0,R.string.ui_189)).setNegativeButton(getString(R.string.ui_007),null).show();
            }).show();
    }
    private void notifyNewStatuses(int count){
        toast(getString(R.string.ui_190)+count);
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
        android.app.NotificationManager manager=getSystemService(android.app.NotificationManager.class);
        if(manager==null||!manager.areNotificationsEnabled())return;
        manager.createNotificationChannel(new android.app.NotificationChannel("statuses",getString(R.string.ui_191),android.app.NotificationManager.IMPORTANCE_DEFAULT));
        android.app.PendingIntent pending=android.app.PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),android.app.PendingIntent.FLAG_IMMUTABLE|android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(10,new android.app.Notification.Builder(this,"statuses").setSmallIcon(R.drawable.ic_gallery)
            .setContentTitle(getString(R.string.ui_192)).setContentText(count+getString(R.string.ui_193)).setAutoCancel(true).setContentIntent(pending).build());
    }
    private void saveHaptic(){
        if(prefs.getBoolean("save_haptic",true))findViewById(R.id.root).performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
    }
    private void fileInfo(StatusFile file){
        io.execute(()->{
            String details=file.name+"\n"+String.format(Locale.US,"%.2f MB",file.size/1048576.0)+"\n"+new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.US).format(new Date(file.modified));
            try{if(file.video){MediaMetadataRetriever r=new MediaMetadataRetriever();try{r.setDataSource(this,file.uri);details+="\n"+r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)+" × "+r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)+"\n"+Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))/1000+" s";}finally{r.release();}}else{try(InputStream in=getContentResolver().openInputStream(file.uri)){BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeStream(in,null,o);details+="\n"+o.outWidth+" × "+o.outHeight;}}}catch(Exception ignored){}
            String result=details;ui.post(()->{if(!isDestroyed())settingsInfo(getString(R.string.ui_179),result);});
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
        ((TextView)findViewById(R.id.emptyHeading)).setText(page == 1 ? getString(R.string.ui_194) : page == 2 ? getString(R.string.ui_195) : getString(R.string.ui_196));
        Button emptyAction = findViewById(R.id.emptyAction);
        emptyAction.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        emptyAction.setText(page == 0 && storedTree() == null ? getString(R.string.ui_143) :
                page == 0 && allFiles.isEmpty() && sourceInstalled() ? getString(R.string.ui_197)+sourceLabel() : getString(R.string.ui_198));
        if (counterText != null) counterText.setText(visibleFiles.size() + getString(R.string.ui_199));
        if(selectionButton != null) selectionButton.setText(selected.isEmpty() ? getString(R.string.ui_200) : getString(R.string.ui_201)+selected.size()+")");
        if (saveAllButton != null) {
            boolean anyUnsaved = false;
            for (StatusFile file : visibleFiles) if (!wasSaved(file)) { anyUnsaved = true; break; }
            saveAllButton.setEnabled(!batchRunning && saving.isEmpty() && anyUnsaved);
        }
        updateAds();
        if (visibleFiles.isEmpty() && !allFiles.isEmpty()) {
            emptyText.setText(getString(R.string.ui_202));
        }
    }

    private boolean wasSaved(StatusFile file) {
        return page != 0 || library.contains(file.fingerprint());
    }

    private void saveOne(StatusFile file){saveOne(file,null);}
    private void saveOne(StatusFile file,Runnable onChanged){
        if(page!=0){manageSaved(file);return;}
        if(batchRunning){toast(getString(R.string.ui_203));return;}
        String key=file.fingerprint();if(!saving.add(key))return;
        applyFilter();
        io.execute(()->{
            LocalLibrary.Entry duplicate=null;String problem=null;
            try{duplicate=saveToGallery(file,null,false,()->destroyed);}
            catch(Exception ex){problem=getString(R.string.ui_205);}
            LocalLibrary.Entry found=duplicate;String error=problem;
            ui.post(()->{
                if(isFinishing()||isDestroyed())return;
                saving.remove(key);applyFilter();
                if(onChanged!=null)onChanged.run();
                if(error!=null){toast(error);return;}
                if(found!=null){if(foreground)showExistingActions(file,found,onChanged);return;}
                saveHaptic();toast(getString(R.string.ui_206));
            });
        });
    }
    private void showExistingActions(StatusFile file,LocalLibrary.Entry existing,Runnable onChanged){
        if(existing==null){toast(getString(R.string.ui_204));return;}
        new android.app.AlertDialog.Builder(this).setTitle(R.string.duplicate_title)
            .setMessage(getString(R.string.duplicate_message,existing.name))
            .setPositiveButton(R.string.duplicate_delete,(d,w)->confirmDeleteExisting(file,existing,onChanged))
            .setNegativeButton(R.string.duplicate_redownload,(d,w)->confirmRedownload(file,existing,onChanged))
            .setNeutralButton(R.string.ui_007,null).show();
    }
    private void confirmDeleteExisting(StatusFile file,LocalLibrary.Entry existing,Runnable onChanged){
        new android.app.AlertDialog.Builder(this).setTitle(R.string.duplicate_delete)
            .setMessage(R.string.duplicate_delete_confirm)
            .setPositiveButton(R.string.duplicate_delete,(d,w)->{
                if(batchRunning||!saving.isEmpty())return;
                String key=file.fingerprint();saving.add(key);applyFilter();
                io.execute(()->{
                    String error=null;
                    try{StatusWorker.deleteExact(this,library,file.uri,file.name,mediaType(file,extension(file)),file.size,existing,()->destroyed);}
                    catch(Exception ex){error=getString(R.string.safe_delete_failed);}
                    String result=error;
                    ui.post(()->{if(isFinishing()||isDestroyed())return;saving.remove(key);applyFilter();
                        toast(result==null?getString(R.string.duplicate_deleted):result);
                        if(onChanged!=null)onChanged.run();
                    });
                });
            }).setNegativeButton(R.string.ui_007,null).show();
    }
    private void confirmRedownload(StatusFile file,LocalLibrary.Entry existing,Runnable onChanged){
        new android.app.AlertDialog.Builder(this).setTitle(R.string.duplicate_redownload)
            .setMessage(R.string.duplicate_redownload_confirm)
            .setPositiveButton(R.string.duplicate_redownload,(d,w)->{
                if(batchRunning||!saving.isEmpty())return;
                String key=file.fingerprint();if(!saving.add(key))return;applyFilter();
                io.execute(()->{
                    LocalLibrary.Entry duplicate=null;String error=null;
                    try{duplicate=saveToGallery(file,existing,false,()->destroyed);}
                    catch(StatusWorker.ReplacementPending ex){error=getString(R.string.safe_replace_pending);}
                    catch(Exception ex){error=getString(R.string.safe_replace_failed);}
                    LocalLibrary.Entry found=duplicate;String result=error;
                    ui.post(()->{
                        if(isFinishing()||isDestroyed())return;
                        saving.remove(key);applyFilter();
                        if(onChanged!=null)onChanged.run();
                        if(result!=null){toast(result);return;}
                        if(found!=null){if(foreground)showExistingActions(file,found,onChanged);return;}
                        saveHaptic();toast(getString(R.string.duplicate_reloaded));
                    });
                });
            }).setNegativeButton(R.string.ui_007,null).show();
    }

    private void refreshPremiumLabel(){if(saveAllButton==null)return;String label=saveAllButton.getText().toString().replaceFirst("^🔒 ","");saveAllButton.setText(PremiumAccess.mark(this,label,PremiumPolicy.Feature.BULK_SAVE));}
    private void saveVisible() { offerBatch(selected.isEmpty()?new ArrayList<>(visibleFiles):selection()); }
    // Preserve the existing free bulk action. Reward is the optional automatic library opening.
    private void offerBatch(ArrayList<StatusFile> files){
        if(page!=0||batchRunning||!saving.isEmpty()||files.isEmpty())return;
        ArrayList<StatusFile> pending=new ArrayList<>();
        for(StatusFile f:files)if(!wasSaved(f))pending.add(f);
        if(pending.size()>1&&!PremiumAccess.require(this,PremiumPolicy.Feature.BULK_SAVE))return;
        if(pending.size()<2||ads==null||!ads.rewardReady()){saveBatch(files);return;}
        final boolean source=isBusiness;
        final Uri tree=storedTree();
        new android.app.AlertDialog.Builder(this).setTitle(R.string.reward_title)
            .setMessage(getString(R.string.reward_message,pending.size()))
            .setPositiveButton(R.string.reward_watch,(d,w)->{
                d.dismiss();
                findViewById(R.id.root).post(()->{
                    if(!sameBatchSource(source,tree))return;
                    ads.showRewarded(result->{
                        if(!sameBatchSource(source,tree))return;
                        if(result==RewardFlow.EARNED)saveBatch(pending,true);
                        else if(result==RewardFlow.UNAVAILABLE){toast(getString(R.string.reward_fallback));saveBatch(pending);}
                        else toast(getString(R.string.reward_skipped));
                    });
                });
            })
            .setNegativeButton(R.string.reward_free,(d,w)->{if(sameBatchSource(source,tree))saveBatch(pending);})
            .setNeutralButton(R.string.ui_007,null).show();
    }
    private boolean sameBatchSource(boolean source,Uri tree){
        return !isFinishing()&&!isDestroyed()&&page==0&&!batchRunning&&saving.isEmpty()&&source==isBusiness&&java.util.Objects.equals(tree,storedTree());
    }
    private void saveBatch(ArrayList<StatusFile> files) {saveBatch(files,false);}
    private void saveBatch(ArrayList<StatusFile> files,boolean openSaved){saveBatch(files,openSaved,false);}
    private void saveBatch(ArrayList<StatusFile> files,boolean openSaved,boolean automatic) {
        if (page != 0 || batchRunning || !saving.isEmpty() || files.isEmpty()) return;
        if(automatic&&!PremiumAccess.allowed(this,PremiumPolicy.Feature.AUTO_SAVE))return;
        if(!automatic){int count=0;for(StatusFile f:files)if(!wasSaved(f))count++;if(count>1&&!PremiumAccess.require(this,PremiumPolicy.Feature.BULK_SAVE))return;}
        cancelBatch = false;
        cancelButton.setVisibility(View.VISIBLE);
        batchRunning = true;
        updateAds();
        saveAllButton.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setMax(files.size());
        progressBar.setProgress(0);
        adapter.notifyDataSetChanged();
        io.execute(() -> {
            int saved = 0, skipped = 0, failed = 0;
            for (int i = 0; i < files.size() && !cancelBatch&&!destroyed; i++) {
                StatusFile file = files.get(i);
                try{
                    LocalLibrary.Entry duplicate=saveToGallery(file,null,automatic,()->destroyed||cancelBatch||(automatic&&(!prefs.getBoolean("auto_save",false)||!PremiumAccess.allowed(this,PremiumPolicy.Feature.AUTO_SAVE))));
                    if(duplicate==null)saved++;else skipped++;
                }catch(StatusWorker.Suppressed ex){skipped++;}
                catch(Exception ex){if(!cancelBatch&&!destroyed)failed++;}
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
                toast(getString(R.string.ui_207) + ok + getString(R.string.ui_208) + old + getString(R.string.ui_209) + bad);
                if(openSaved&&ok>0&&!cancelBatch&&foreground&&page==0)setPage(1);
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

    private LocalLibrary.Entry saveToGallery(StatusFile file,LocalLibrary.Entry replacing,boolean automatic,java.util.function.BooleanSupplier stop)throws IOException{
        return StatusWorker.save(this,library,file.uri,file.fingerprint(),mediaType(file,extension(file)),extension(file),file.video,file.size,automatic,file.name,replacing,stop);
    }

    /** SAF providers may not implement thumbnail generation. Decode a safe local fallback. */
    private Bitmap getThumbnail(StatusFile file, int requestedWidth, int requestedHeight) {
        try {
            return getContentResolver().loadThumbnail(file.uri, new Size(requestedWidth, requestedHeight), null);
        } catch (Exception | OutOfMemoryError ignored) { }
        if (file.video) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(file.uri, "r")) {
                if (fd == null) return null;
                retriever.setDataSource(fd.getFileDescriptor());
                Bitmap frame = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,requestedWidth,requestedHeight);
                if (frame == null) return null;
                float scale = Math.min(1f, Math.min(
                    (float) requestedWidth / frame.getWidth(), (float) requestedHeight / frame.getHeight()));
                if (scale >= 1f) return frame;
                Bitmap scaled = Bitmap.createScaledBitmap(frame,
                    Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
                if (scaled != frame) frame.recycle();
                return scaled;
            } catch (Exception | OutOfMemoryError ignored) { return null; }
            finally { try { retriever.release(); } catch (Exception ignored) { } }
        }
        try (InputStream stream = getContentResolver().openInputStream(file.uri)) {
            if (stream == null) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(stream, null, options);
            int inSample = 1;
            while (options.outWidth / inSample > requestedWidth * 2L
                || options.outHeight / inSample > requestedHeight * 2L) inSample *= 2;
            options.inJustDecodeBounds = false;
            options.inSampleSize = inSample;
            try (InputStream second = getContentResolver().openInputStream(file.uri)) {
                return second == null ? null : BitmapFactory.decodeStream(second, null, options);
            }
        } catch (Exception | OutOfMemoryError ignored) { return null; }
    }

    private void showPreview(StatusFile file) {
        Dialog dialog = new Dialog(this);
        dialog.setContentView(R.layout.dialog_preview);
        View previewRoot=dialog.findViewById(R.id.previewRoot);
        if(Build.VERSION.SDK_INT>=35){
            previewRoot.setOnApplyWindowInsetsListener((v,insets)->{
                Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
                int p=settingsDp(12);v.setPadding(p+bars.left,p+bars.top,p+bars.right,p+bars.bottom);return insets;
            });
        }
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        TextView title = dialog.findViewById(R.id.previewTitle);
        title.setText(file.name);
        TextView meta=dialog.findViewById(R.id.previewMeta);
        String sizeLabel=String.format(Locale.getDefault(),"%.1f MB",file.size/1048576.0);
        meta.setText(getString(file.video?R.string.preview_video_meta:R.string.preview_image_meta,sizeLabel));
        ImageView image = dialog.findViewById(R.id.previewImage);
        VideoView video = dialog.findViewById(R.id.previewVideo);
        Button save = dialog.findViewById(R.id.previewSave);
        Button close = dialog.findViewById(R.id.previewClose);
        Button share = dialog.findViewById(R.id.previewShare);
        boolean alreadySaved=page==0&&wasSaved(file);
        save.setText(page==0?(alreadySaved?getString(R.string.duplicate_options):getString(R.string.ui_055)):getString(R.string.ui_210));
        save.setOnClickListener(v -> saveOne(file,()->{
            if(dialog.isShowing()){boolean nowSaved=page==0&&wasSaved(file);save.setText(page==0?(nowSaved?getString(R.string.duplicate_options):getString(R.string.ui_055)):getString(R.string.ui_210));save.setEnabled(!saving.contains(file.fingerprint()));paint(save,!nowSaved);}
        }));
        title.setOnLongClickListener(v->{fileInfo(file);return true;});
        share.setOnLongClickListener(v->{shareToWhatsApp(file);return true;});
        share.setOnClickListener(v -> shareStatus(file));
        close.setOnClickListener(v -> dialog.dismiss());
        paint(save,true);paint(share,false);paint(close,false);
        for(int id:new int[]{R.id.previewTrim,R.id.previewAudio,R.id.previewEdit,R.id.trimSave,R.id.imageRotate,R.id.imageCrop,R.id.imageResize,R.id.imageSave,R.id.imageReset}){
            paint(dialog.findViewById(id),id==R.id.trimSave||id==R.id.imageSave);
        }
        dialog.show();previewRoot.requestApplyInsets();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (file.video) {
            setupVideoTools(dialog,file,video);
            image.setVisibility(View.GONE);
            video.setVisibility(View.VISIBLE);
            MediaController controls = new MediaController(this);
            controls.setAnchorView(video);
            video.setMediaController(controls);
            activePreviewVideo=video;video.setKeepScreenOn(true);
            video.setVideoURI(file.uri);
            video.setOnPreparedListener(mp -> { if(!dialog.isShowing()||isFinishing()||isDestroyed()){video.stopPlayback();return;}mp.setLooping(false); video.start();
                meta.setText(getString(R.string.preview_video_meta,sizeLabel)+" • "+(mp.getDuration()/1000)+getString(R.string.ui_211));
                title.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.ui_212))
                    .setItems(new String[]{"0.5x","1x","1.5x","2x"}, (d,w)-> {try{mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(new float[]{.5f,1f,1.5f,2f}[w]));}catch(Exception ex){toast(getString(R.string.ui_213));}}).show());
            });
            video.setOnErrorListener((mp, what, extra) -> {
                toast(getString(R.string.ui_214));
                return true;
            });
            dialog.setOnDismissListener(d -> {video.stopPlayback();video.setKeepScreenOn(false);if(activePreviewVideo==video)activePreviewVideo=null;});
        } else {
            setupImageTools(dialog,file,image);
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
            previewExecutor.execute(() -> {
                Bitmap bitmap = getThumbnail(file, 1200, 1600);
                ui.post(() -> {
                    if (!dialog.isShowing() || isFinishing() || isDestroyed()) {if(bitmap!=null&&!bitmap.isRecycled())bitmap.recycle();return;}
                    if(Boolean.TRUE.equals(image.getTag())){if(bitmap!=null&&!bitmap.isRecycled())bitmap.recycle();return;}
                    if(bitmap!=null)image.setImageBitmap(bitmap);
                    else if(dialog.findViewById(R.id.imageEditPanel).getVisibility()!=View.VISIBLE)toast(getString(R.string.ui_215));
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
            startActivity(Intent.createChooser(send, getString(R.string.ui_216)));
        } catch (Exception e) {
            toast(getString(R.string.ui_217));
        }
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        outState.putInt("filter", filter);
        outState.putBoolean("unsaved", unsavedOnly);
        outState.putBoolean("pending_folder_business",pendingFolderBusiness);
        outState.putBoolean("folder_picker_open",folderPickerOpen);
        outState.putBoolean("attempted_legacy",attemptedLegacy);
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
            save.setText(page!=0?getString(R.string.ui_210):saved?getString(R.string.duplicate_options):pending?getString(R.string.ui_219):getString(R.string.ui_220));
            save.setEnabled(page!=0 || (!pending && !batchRunning));
            paint(save,page==0&&!pending&&!saved);
            MediaSelectionIndicator.bind(view,selected.contains(file.uri.toString()),accentColor(),()->toggleSelection(file));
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
                    if(destroyed)return;
                    Bitmap loaded = thumbnailCache.get(key);
                    if(loaded==null)loaded=getThumbnail(file, 340, 340);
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

    @Override public void onTrimMemory(int level){super.onTrimMemory(level);if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)thumbnailCache.evictAll();}
    @Override protected void onDestroy() {
        destroyed=true;cancelBatch=true;
        previewExecutor.shutdownNow();
        if(activePreviewVideo!=null){try{activePreviewVideo.stopPlayback();}catch(Exception ignored){}activePreviewVideo=null;}
        thumbnailCache.evictAll();
        if(billing!=null)billing.destroy();
        if(ads!=null)ads.destroy();
        scanGeneration.incrementAndGet();
        if(editor!=null)editor.cancel();
        io.shutdown();
        thumbs.shutdownNow();
        super.onDestroy();
    }
}
