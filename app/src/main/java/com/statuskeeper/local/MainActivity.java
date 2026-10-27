package com.statuskeeper.local;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.*;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** A local-only saver for previously-viewed WhatsApp statuses with user-granted SAF access. */
public class MainActivity extends Activity {
    private static final int PICK_FOLDER = 71;
    private static final int GREEN = Color.rgb(8,117,73);
    private static final int BG = Color.rgb(247,250,248);
    private static final int DARK = Color.rgb(24,66,45);
    private static final String PREF = "status_keeper";
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
    private final ArrayList<Item> all = new ArrayList<>();
    private final ArrayList<Item> shown = new ArrayList<>();
    private final HashMap<String,Bitmap> cache = new HashMap<>();
    private SharedPreferences prefs;
    private LinearLayout root;
    private GridView grid;
    private TextView message, counts, sourceText;
    private Button personal, business, filterAll, filterImage, filterVideo, saveAll;
    private BaseAdapter adapter;
    private boolean businessSource = false;
    private boolean busy = false;
    private int filter = 0;
    private int scanId = 0;

    static final class Item {
        Uri uri;
        String name, mime;
        boolean video;
        long size;
        Item(Uri u, String n, String m, boolean v, long s) {
            uri=u;name=n;mime=m;video=v;size=s;
        }
        String key() { return uri.toString()+"|"+size; }
    }

    int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }
    LinearLayout.LayoutParams lp(int w,int h) { return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h)); }
    GradientDrawable bg(int color,int radius) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    TextView text(String value,int size,int color) {
        TextView v=new TextView(this);
        v.setText(value);v.setTextSize(size);v.setTextColor(color);v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    Button button(String title) {
        Button b=new Button(this);
        b.setText(title);b.setTextSize(12);b.setAllCaps(false);
        b.setPadding(dp(5),0,dp(5),0);
        b.setMinHeight(0);b.setMinimumHeight(0);
        return b;
    }
    void paint(Button b,boolean active) {
        b.setBackgroundTintList(ColorStateList.valueOf(active?GREEN:Color.rgb(223,237,228)));
        b.setTextColor(active?Color.WHITE:DARK);
    }
    void toast(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences(PREF,MODE_PRIVATE);
        businessSource=prefs.getBoolean("business",false);
        buildUi();
        refresh();
    }
    void buildUi() {
        root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14),dp(12),dp(14),dp(6));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=35) {
            root.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets s=insets.getInsets(WindowInsets.Type.systemBars());
                root.setPadding(dp(14)+s.left,dp(12)+s.top,dp(14)+s.right,dp(6)+s.bottom);
                return insets;
            });
            root.requestApplyInsets();
        }

        LinearLayout hero=new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18),dp(16),dp(18),dp(16));
        hero.setBackground(bg(GREEN,20));
        TextView heading=text("حافظ الحالات",26,Color.WHITE);
        heading.setTypeface(null,1);
        hero.addView(heading);
        TextView subtitle=text("احفظ الصور والفيديوهات اللي شوفتها على واتساب",13,Color.WHITE);
        subtitle.setPadding(0,dp(6),0,0);
        hero.addView(subtitle);
        root.addView(hero,lp(-1,-2));

        LinearLayout modes=new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        modes.setPadding(0,dp(10),0,0);
        personal=button("واتساب العادي");
        business=button("واتساب بيزنس");
        modes.addView(personal,new LinearLayout.LayoutParams(0,dp(43),1));
        modes.addView(business,new LinearLayout.LayoutParams(0,dp(43),1));
        root.addView(modes,lp(-1,-2));
        personal.setOnClickListener(v->switchSource(false));
        business.setOnClickListener(v->switchSource(true));

        sourceText=text("اختار مجلد الحالات الأول",12,DARK);
        sourceText.setPadding(dp(8),dp(10),dp(8),dp(6));
        root.addView(sourceText,lp(-1,-2));

        LinearLayout actions=new LinearLayout(this);
        Button choose=button("اختيار المجلد");
        Button update=button("تحديث الحالات");
        actions.addView(choose,new LinearLayout.LayoutParams(0,dp(43),1));
        actions.addView(update,new LinearLayout.LayoutParams(0,dp(43),1));
        root.addView(actions,lp(-1,-2));
        choose.setOnClickListener(v->chooseFolder());
        update.setOnClickListener(v->refresh());

        LinearLayout filters=new LinearLayout(this);
        filters.setPadding(0,dp(10),0,0);
        filterAll=button("الكل");
        filterImage=button("الصور");
        filterVideo=button("الفيديوهات");
        for(Button b:new Button[]{filterAll,filterImage,filterVideo})
            filters.addView(b,new LinearLayout.LayoutParams(0,dp(40),1));
        root.addView(filters,lp(-1,-2));
        filterAll.setOnClickListener(v->apply(0));
        filterImage.setOnClickListener(v->apply(1));
        filterVideo.setOnClickListener(v->apply(2));

        counts=text("0 حالة",14,DARK);
        counts.setPadding(dp(5),dp(9),dp(5),dp(4));
        root.addView(counts,lp(-1,-2));
        grid=new GridView(this);
        grid.setNumColumns(2);
        grid.setHorizontalSpacing(dp(10));
        grid.setVerticalSpacing(dp(10));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setClipToPadding(false);
        grid.setPadding(0,dp(4),0,dp(8));
        root.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        adapter=new BaseAdapter(){
            @Override public int getCount(){return shown.size();}
            @Override public Object getItem(int p){return shown.get(p);}
            @Override public long getItemId(int p){return p;}
            @Override public View getView(int p,View convert,ViewGroup parent){
                Item item=shown.get(p);
                LinearLayout card=new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(bg(Color.WHITE,14));
                card.setPadding(dp(7),dp(7),dp(7),dp(7));
                ImageView thumb=new ImageView(MainActivity.this);
                thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                thumb.setBackground(bg(Color.rgb(220,232,223),12));
                card.addView(thumb,new LinearLayout.LayoutParams(-1,dp(145)));
                TextView name=text((item.video?"▶ ":"▣ ")+item.name,12,DARK);
                name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                card.addView(name,lp(-1,30));
                Button save=button(prefs.getBoolean("saved_"+item.key(),false)?"✓ محفوظ":"↓ حفظ");
                paint(save,true);
                card.addView(save,lp(-1,38));
                save.setOnClickListener(v->save(item));
                thumb.setOnClickListener(v->preview(item));
                card.setOnClickListener(v->preview(item));
                loadThumbnail(item,thumb);
                return card;
            }
        };
        grid.setAdapter(adapter);
        message=text("",12,DARK);
        message.setGravity(Gravity.CENTER);
        root.addView(message,lp(-1,34));
        saveAll=button("حفظ جميع الحالات الظاهرة");
        paint(saveAll,true);
        root.addView(saveAll,lp(-1,48));
        saveAll.setOnClickListener(v->saveVisible());
        styleButtons();
    }

    void styleButtons() {
        paint(personal,!businessSource);paint(business,businessSource);
        paint(filterAll,filter==0);paint(filterImage,filter==1);paint(filterVideo,filter==2);
    }
    String key() {return businessSource?"folder_biz":"folder_personal";}
    Uri selectedTree() {
        String value=prefs.getString(key(),"");
        return value.isEmpty()?null:Uri.parse(value);
    }
    void switchSource(boolean next) {
        if(businessSource==next)return;
        businessSource=next;
        prefs.edit().putBoolean("business",next).apply();
        styleButtons();refresh();
    }
    void apply(int next) {
        filter=next;
        shown.clear();
        for(Item f:all)if(next==0 || (next==2)==f.video)shown.add(f);
        counts.setText(shown.size()+" حالة | "+all.size()+" إجمالي");
        adapter.notifyDataSetChanged();
        saveAll.setEnabled(!shown.isEmpty()&&!busy);
        styleButtons();
    }
    void chooseFolder() {
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        String path=businessSource?
            "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media":
            "primary:Android/media/com.whatsapp/WhatsApp/Media";
        try {
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents",path));
        }catch(Exception ignored){}
        try{startActivityForResult(i,PICK_FOLDER);}
        catch(Exception ex){toast("تعذر فتح منتقي المجلدات");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data) {
        super.onActivityResult(req,result,data);
        if(req!=PICK_FOLDER||result!=RESULT_OK||data==null||data.getData()==null)return;
        try{
            Uri u=data.getData();
            getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            prefs.edit().putString(key(),u.toString()).apply();
            refresh();
        }catch(Exception ex){toast("تعذر حفظ إذن الوصول للمجلد");}
    }

    String childId(Uri tree) {return DocumentsContract.getTreeDocumentId(tree);}
    List<Item> findFiles(Uri tree,String id,int depth)throws Exception {
        List<Item> out=new ArrayList<>();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        String[] proj={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE};
        try(Cursor c=getContentResolver().query(children,proj,null,null,null)){
            if(c==null)throw new IOException("No access to selected folder");
            while(c.moveToNext()){
                String doc=c.getString(0),name=c.getString(1),mime=c.getString(2);
                if(name==null || mime==null)continue;
                boolean folder=DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                if(folder) {
                    if(depth==0 && (name.equals(".Statuses")||name.equalsIgnoreCase("Statuses"))) {
                        out.addAll(findFiles(tree,doc,1));
                    }
                } else {
                    String ext=name.toLowerCase(Locale.ROOT);
                    boolean video=mime.startsWith("video/")||ext.endsWith(".mp4")||ext.endsWith(".3gp");
                    boolean img=mime.startsWith("image/")||ext.endsWith(".jpg")||ext.endsWith(".jpeg")||ext.endsWith(".png")||ext.endsWith(".webp");
                    if(video||img){
                        long size=c.isNull(3)?0:c.getLong(3);
                        out.add(new Item(DocumentsContract.buildDocumentUriUsingTree(tree,doc),name,mime,video,size));
                    }
                }
            }
        }
        return out;
    }
    void refresh() {
        Uri tree=selectedTree();
        int token=++scanId;
        all.clear();shown.clear();cache.clear();
        adapter.notifyDataSetChanged();
        sourceText.setText(tree==null?"اختار مجلد Media أو .Statuses علشان تعرض الحالات":"المجلد متصل • اضغط تحديث بعد مشاهدة حالات جديدة");
        if(tree==null){message.setText("لم يتم اختيار مجلد للحالات");apply(filter);return;}
        message.setText("جاري البحث عن الحالات…");
        executor.execute(()->{
            try{
                ArrayList<Item> found=new ArrayList<>(findFiles(tree,childId(tree),0));
                if(found.isEmpty()) {
                    // If the picked folder is already .Statuses, its direct files were returned above.
                }
                found.sort((a,b)->b.name.compareToIgnoreCase(a.name));
                runOnUiThread(()->{
                    if(token!=scanId||isFinishing())return;
                    all.addAll(found);apply(filter);
                    message.setText(found.isEmpty()?"لا توجد حالات ظاهرة؛ افتحها في واتساب أولًا أو اختار مجلد .Statuses":"اضغط على صورة لمعاينتها أو على حفظ");
                });
            }catch(Exception e){
                runOnUiThread(()->{
                    if(token!=scanId||isFinishing())return;
                    message.setText("تعذر قراءة المجلد على هذا الجهاز");
                    toast("قد يكون أندرويد منع الوصول للمجلد؛ جرب اختيار .Statuses مباشرة");
                });
            }
        });
    }
    void loadThumbnail(Item item,ImageView view) {
        String k=item.key();
        Bitmap bitmap=cache.get(k);
        if(bitmap!=null){view.setImageBitmap(bitmap);return;}
        view.setTag(k);
        thumbnails.execute(()->{
            Bitmap img=null;
            try{img=getContentResolver().loadThumbnail(item.uri,new Size(360,360),null);}
            catch(Exception ignored){}
            if(img==null && !item.video){
                try(InputStream in=getContentResolver().openInputStream(item.uri)){
                    BitmapFactory.Options opt=new BitmapFactory.Options();opt.inSampleSize=4;
                    img=BitmapFactory.decodeStream(in,null,opt);
                }catch(Exception ignored){}
            }
            final Bitmap ready=img;
            runOnUiThread(()->{
                if(isFinishing()||ready==null)return;
                cache.put(k,ready);
                if(k.equals(view.getTag()))view.setImageBitmap(ready);
            });
        });
    }
    void preview(Item item) {
        Dialog dialog=new Dialog(this);
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.WHITE);
        layout.setPadding(dp(12),dp(12),dp(12),dp(12));
        TextView name=text(item.name,16,DARK);
        layout.addView(name,lp(-1,45));
        if(item.video){
            VideoView video=new VideoView(this);
            layout.addView(video,lp(-1,310));
            video.setVideoURI(item.uri);
            video.setOnPreparedListener(mp->{mp.setLooping(true);video.start();});
            dialog.setOnDismissListener(v->video.stopPlayback());
        }else{
            ImageView image=new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            layout.addView(image,lp(-1,310));
            loadThumbnail(item,image);
        }
        Button save=button("حفظ في المعرض");
        paint(save,true);
        layout.addView(save,lp(-1,50));
        save.setOnClickListener(v->save(item));
        dialog.setContentView(layout);
        dialog.show();
        Window w=dialog.getWindow();
        if(w!=null)w.setLayout(getResources().getDisplayMetrics().widthPixels-dp(24),-2);
    }
    void save(Item item) {
        if(busy)return;
        busy=true;saveAll.setEnabled(false);
        executor.execute(()->{
            boolean success=false;
            try{write(item);success=true;}catch(Exception ignored){}
            final boolean ok=success;
            runOnUiThread(()->{
                busy=false;apply(filter);
                toast(ok?"تم حفظ الحالة في معرض الهاتف":"تعذر حفظ الحالة؛ تأكد من إذن المجلد");
            });
        });
    }
    void saveVisible() {
        if(busy||shown.isEmpty())return;
        busy=true;saveAll.setEnabled(false);
        ArrayList<Item> queue=new ArrayList<>(shown);
        message.setText("جاري حفظ "+queue.size()+" حالة…");
        executor.execute(()->{
            int ok=0,old=0,failed=0;
            for(Item f:queue){
                if(prefs.getBoolean("saved_"+f.key(),false)){old++;continue;}
                try{write(f);ok++;}catch(Exception ignored){failed++;}
            }
            int good=ok,previous=old,bad=failed;
            runOnUiThread(()->{
                busy=false;apply(filter);
                message.setText("تم حفظ "+good+" • محفوظة سابقًا "+previous+" • فشل "+bad);
            });
        });
    }
    void write(Item item)throws IOException {
        String lower=item.name.toLowerCase(Locale.ROOT);
        String ext=item.video?".mp4":".jpg";
        for(String e:new String[]{".jpg",".jpeg",".png",".webp",".heic",".mp4",".3gp",".mov"}){
            if(lower.endsWith(e)){ext=e;break;}
        }
        String mime=item.mime!=null&&(item.mime.startsWith("video/")||item.mime.startsWith("image/"))?item.mime:
                item.video?"video/mp4":"image/jpeg";
        ContentValues values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,"status_"+System.currentTimeMillis()+"_"+Math.abs(item.key().hashCode())+ext);
        values.put(MediaStore.MediaColumns.MIME_TYPE,mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,(item.video?"Movies":"Pictures")+"/StatusKeeper");
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri collection=item.video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri target=getContentResolver().insert(collection,values);
        if(target==null)throw new IOException("MediaStore insert failed");
        boolean done=false;
        try{
            try(InputStream in=getContentResolver().openInputStream(item.uri);
                OutputStream out=getContentResolver().openOutputStream(target,"w")){
                if(in==null||out==null)throw new IOException("Cannot open media");
                byte[] b=new byte[65536];
                int n;while((n=in.read(b))!=-1)out.write(b,0,n);
            }
            ContentValues ready=new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING,0);
            if(getContentResolver().update(target,ready,null,null)<1)throw new IOException("Cannot publish");
            prefs.edit().putBoolean("saved_"+item.key(),true).apply();
            done=true;
        }finally{if(!done)try{getContentResolver().delete(target,null,null);}catch(Exception ignored){}}
    }
    @Override protected void onDestroy(){
        scanId++;executor.shutdownNow();thumbnails.shutdownNow();super.onDestroy();
    }
}
