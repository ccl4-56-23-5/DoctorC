package local.bookdoctorc;

import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.example.clmplayer.LibraryItem;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class AudiobookShelf {
    private record Series(String id, String name, List<LibraryItem> entries) {}

    private static final int PAGE_SIZE = 36;
    private final Map<LibraryItem,ImageView> episodeArt=new LinkedHashMap<>();
    private PosterGrid wall;
    /** Width comes from the measured episode pane, including split-window and tablet layouts. */
    static final class PosterGrid extends android.view.ViewGroup {
        private final int count, gap;
        private final int[] bottoms;
        private int[] offsets=new int[0], lanes=new int[0];
        PosterGrid(ShelfUi ui,int count){
            super(ui.context);
            this.count=count;
            bottoms=new int[count];
            gap=ui.dp(10);
        }
        @Override public void onViewAdded(View child){
            super.onViewAdded(child);
            int size=getChildCount();
            if(offsets.length<size){
                int capacity=Math.max(PAGE_SIZE,2*size);
                offsets=new int[capacity];
                lanes=new int[capacity];
            }
        }
        int getColumnCount(){return count;}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int width=MeasureSpec.getSize(widthSpec);
            if(MeasureSpec.getMode(widthSpec)==MeasureSpec.UNSPECIFIED)width=count*gap;
            int childWidth=Math.max(1,width/count-gap);
            int exact=MeasureSpec.makeMeasureSpec(childWidth,MeasureSpec.EXACTLY);
            int n=getChildCount();
            java.util.Arrays.fill(bottoms,0);
            int height=0;
            for(int i=0;i<n;i++){
                View child=getChildAt(i);
                child.measure(exact,MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                int lane=PosterLayout.shortest(bottoms);
                lanes[i]=lane;
                offsets[i]=bottoms[lane]+gap;
                bottoms[lane]=offsets[i]+child.getMeasuredHeight()+gap;
                height=Math.max(height,bottoms[lane]);
            }
            setMeasuredDimension(width,resolveSize(height,heightSpec));
        }
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            for(int i=0;i<getChildCount();i++){
                View child=getChildAt(i);
                int column=getLayoutDirection()==LAYOUT_DIRECTION_RTL?count-1-lanes[i]:lanes[i];
                int x=column*getWidth()/count+gap/2,y=offsets[i];
                child.layout(x,y,x+child.getMeasuredWidth(),y+child.getMeasuredHeight());
            }
        }
    }
    private final Map<LibraryItem,Float> aspect=new java.util.WeakHashMap<>();
    private final android.widget.ProgressBar progress;
    private final TextView chapter;
    private TrackViewport viewport;
    private final int columns;
    private int shown;
    private boolean appending;
    private final android.graphics.Rect area=new android.graphics.Rect();
    static int episodeColumns(int width){
        if(width<600)return 3;
        if(width<840)return 4;
        return width>=1100?5:4;
    }
    private static final int[] STATIONS = {R.drawable.mook_station_0, R.drawable.mook_station_1, R.drawable.mook_station_2};
    private final MainActivity activity;
    private final ShelfUi ui;
    private final DesignHome.Palette colors;
    private final DesignHome.ShelfContent shelf;
    private final View coast;
    private final ClmPlayback playback;
    private final AudiobookCatalog catalog;
    private final ImageView poster;
    private final LinearLayout headlineCopy;
    private final Map<Series, ImageView> thumbnails = new LinkedHashMap<>();
    private LibraryItem featured;
    private final TextView title, resume, time, totals, status;
    private final LinearLayout stations;
    private final SeriesSlide episodes;
    private final Map<LibraryItem, TextView> names = new LinkedHashMap<>();
    private final Map<LibraryItem, LinearLayout> badges = new LinkedHashMap<>();
    private final Runnable observer = this::refresh;
    private final Runnable catalogObserver = this::syncTitles;
    private List<LibraryItem> displayed = null;
    private List<Series> series = List.of();
    private Series selected;
    private int visibleEpisodes = PAGE_SIZE;
    private long nextStats;
    private LocalDate statsDay;

    AudiobookShelf(MainActivity activity, ShelfUi ui, LinearLayout root, ClmPlayback playback) {
        this.activity = activity;
        this.ui = ui;
        this.playback = playback;
        catalog = playback.getCatalog();
        int window=activity.getResources().getConfiguration().screenWidthDp;
        columns=episodeColumns(window);
        colors = DesignHome.podcast(ui.dark);
        boolean wide = window>=840;
        DesignHome.header(activity, ui, colors, root, "播客", false, "搜索播客", this::search);
        shelf = new DesignHome.ShelfContent(activity, ui, root, colors, "正在读取播客目录…");

        LinearLayout left=ui.column();
        LinearLayout intro=wide?left:shelf.body;
        FrameLayout spotlight = DesignHome.hero(ui, R.drawable.podcast_coast, 200, .76f, 0xc4102036);
        spotlight.setBackground(ui.cardShape(0xff102036));
        coast = spotlight.getChildAt(0);
        poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams art = new FrameLayout.LayoutParams(ui.dp(108),
                ShelfUi.MATCH, Gravity.CENTER_VERTICAL | Gravity.END);
        art.setMargins(0, ui.dp(23), ui.dp(23), ui.dp(23));
        spotlight.addView(poster, art);
        spotlight.setTag(R.id.motion_art,poster);
        LinearLayout copy = headlineCopy = DesignHome.heroText(ui, spotlight, 18);
        title = ui.text("暂无播放记录", 23, 0xfffff1e9, true);
        chapter=ui.text("我的播客",12,0xffffca99,true);

        DesignHome.truncate(chapter);
        copy.addView(chapter);
        ui.spacer(copy,7);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setMaxWidth(ui.dp(wide ? Math.max(320, activity.getResources().getConfiguration().screenWidthDp / 2) : 245));
        copy.addView(title, new LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP));
        ui.spacer(copy, 13);
        resume = DesignHome.action(ui, "▶  继续收听", 0xff182634, 0xfffff8ea, 20, anchor -> {
            ClmPlayback.LastListened last = playback.lastListened();
            if (last != null) {
                activity.openAudioItem(last.getItem(), spotlight, ui.dp(23));
            }
        });
        copy.addView(resume, new LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP));
        progress=new android.widget.ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xffff9867));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55ffffff));
        FrameLayout.LayoutParams bar=new FrameLayout.LayoutParams(-1,ui.dp(8),Gravity.BOTTOM);
        bar.setMargins(ui.dp(25),0,ui.dp(25),ui.dp(9));
        spotlight.addView(progress,bar);
        intro.addView(spotlight);
        ui.spacer(intro, 4);

        LinearLayout strip = ui.row();
        time = ui.text("", 12, colors.accent(), true);
        time.setSingleLine();
        strip.addView(time);
        totals = ui.text("", 11, colors.muted(), false);
        totals.setPadding(ui.dp(9), 0, ui.dp(2), 0);
        DesignHome.truncate(totals);
        strip.addView(totals, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        TextView recent = DesignHome.action(ui, "最近收听  ›", colors.accent(), 0, 7, this::showRecent);
        recent.setTextSize(12);
        recent.setPadding(ui.dp(5), 0, ui.dp(2), 0);
        strip.addView(recent);
        intro.addView(strip, new LinearLayout.LayoutParams(ShelfUi.MATCH, ui.dp(49)));



        wide=window>=840;
        LinearLayout browser = wide ? ui.row() : ui.column();
        browser.setGravity(Gravity.TOP);

        LinearLayout navHeader = ui.row();
        TextView label = ui.text("节目系列", 18, colors.ink(), true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(label, true);
        navHeader.addView(label, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        left.addView(navHeader);
        ui.spacer(left, 7);
        stations = wide ? ui.column() : ui.row();
        if(wide)left.addView(stations);
        else{
            HorizontalScrollView rail=new HorizontalScrollView(activity);
            rail.setHorizontalScrollBarEnabled(false);
            rail.addView(stations);
            left.addView(rail);
        }
        LinearLayout.LayoutParams leftSize = new LinearLayout.LayoutParams(wide ? 0 : ShelfUi.MATCH, ShelfUi.WRAP, wide ? 1.48f : 0);
        if (wide) leftSize.rightMargin = ui.dp(20);
        else leftSize.bottomMargin = ui.dp(15);
        browser.addView(left, leftSize);

        episodes = new SeriesSlide(ui);
        browser.addView(episodes, new LinearLayout.LayoutParams(wide ? 0 : ShelfUi.MATCH, ShelfUi.WRAP, wide ? 2.52f : 0));
        shelf.body.addView(browser);
        status = ui.text("", 13, colors.muted(), false);
        status.setPadding(0, ui.dp(12), 0, 0);
        shelf.body.addView(status);

        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { attach(); }
            @Override public void onViewDetachedFromWindow(View v) {
                playback.removeObserver(observer);
                catalog.removeObserver(catalogObserver);
                catalog.prepareNeighbors(List.of());
            }
        });
        if (root.isAttachedToWindow()) attach();
        else refresh();
    }

    void bindLocator(FrameLayout host,TrackViewport viewport){
        TrackLocator locator=new TrackLocator(ui,MusicPlayback.get(activity),host,viewport,episodes,GlassDock.stripBottomPx(ui),null);
        this.viewport=viewport;
        locator.podcasts(playback,()->wall,()->true,()->{
            LibraryItem now=playback.currentItem();
            for(Series group:series){
                int index=-1;
                for(int i=0;i<group.entries().size();i++)if(group.entries().get(i).getUri().equals(now.getUri())){index=i;break;}
                if(index<0)continue;
                boolean changed=selected!=group;
                selected=group;
                visibleEpisodes=Math.max(PAGE_SIZE,index+1);
                activity.settings().edit().putString("home_podcast_series",group.id()).apply();
                drawLists(changed);return;
            }
            activity.toast("当前节目不在播客目录中");
        });
    }

    private void attach() {
        playback.addObserver(observer);
        syncArtwork();
        catalog.addObserver(catalogObserver);
        nextStats = 0;
        refresh();
    }

    void onViewportChanged() {
        refresh();
        syncProgress();
        loadVisible();
    }

    private void refresh() {
        if (!shelf.showWhenReady(playback.getLibraryReady())) return;
        ClmPlayback.LastListened last = playback.lastListened();
        String headline = last == null ? "暂无播放记录" : last.getTitle();
        if (!TextUtils.equals(title.getText(), headline)) title.setText(headline);
        LibraryItem latest = last == null ? null : last.getItem();
        String context=last==null?"我的播客":latest.getFolder()+"  /  第"+(last.getIndex()+1)+"集";
        if(!TextUtils.equals(context,chapter.getText()))chapter.setText(context);
        progress.setVisibility(last==null?View.INVISIBLE:View.VISIBLE);
        if(last!=null && (latest!=featured || android.os.SystemClock.elapsedRealtime()>=nextStats)){
            Integer pct=playback.listenedPercent(latest);
            progress.setProgress(pct==null?0:pct);
        }
        if (!java.util.Objects.equals(featured, latest)) {
            featured = latest;
            syncArtwork();
        }
        resume.setVisibility(last == null ? View.GONE : View.VISIBLE);
        LocalDate today = LocalDate.now();
        long now = SystemClock.elapsedRealtime();
        if (now >= nextStats || !today.equals(statsDay)) {
            long millis = Library.get(activity).dailyTotals(today.toString(), today.plusDays(1).toString(), true)
                    .getOrDefault(today.toString(), 0L);
            time.setText(activity.getString(R.string.podcast_today,millis/60000));
            nextStats = now + 5_000;
            statsDay = today;
            if (activity.isAudioShelfCurrent()) syncProgress();
        }

        List<LibraryItem> sources = playback.getEntries();
        if (!sources.equals(displayed)) {
            displayed = sources;
            Map<String, Series> grouped = new LinkedHashMap<>();
            for (LibraryItem item : sources) {
                grouped.computeIfAbsent(item.getFolderId(), id -> new Series(id, item.getFolder(), new ArrayList<>()))
                        .entries().add(item);
            }
            series = List.copyOf(grouped.values());
            String id = selected == null ? activity.settings().getString("home_podcast_series", "") : selected.id();
            selected = grouped.getOrDefault(id, series.isEmpty() ? null : series.get(0));
            totals.setText(activity.getString(R.string.podcast_stats,series.size(),sources.size()));
            drawLists(false);
        }
        String note = playback.getScanError() != null ? "无法扫描文件夹，请重新选择目录"
                : sources.isEmpty() ? "在「我的」选择播客文件夹" : "";
        if (!TextUtils.equals(status.getText(), note)) status.setText(note);
        status.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void drawLists(boolean slide) {
        int window=activity.getResources().getConfiguration().screenWidthDp;
        boolean wide=window>=840;
        stations.removeAllViews();
        thumbnails.clear();
        for (int index = 0; index < series.size(); index++) {
            Series group = series.get(index);
            boolean active = group == selected;
            LinearLayout station=ui.row();
            station.setGravity(Gravity.CENTER_VERTICAL);
            station.setPadding(ui.dp(8),ui.dp(6),ui.dp(12),ui.dp(6));
            int selectedColor=ui.dark?0xffffeece:0xff1c2c39;
            station.setBackground(ui.cardShape(active&&!wide?selectedColor:active||!wide?colors.selected():0));
            Transitions.attachPress(station,.97f);
            ImageView photo=new ImageView(activity);
            thumbnails.put(group,photo);
            photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            photo.setBackground(ui.cardShape(colors.paper()));
            photo.setClipToOutline(true);
            int side=ui.dp(wide?44:30);
            station.addView(photo,new LinearLayout.LayoutParams(side,side));
            TextView name=ui.text(group.name(),wide?15:13,active?(wide?colors.accent():ui.dark?0xff19232a:0xffffffff):colors.ink(),true);
            name.setPadding(ui.dp(9),0,ui.dp(6),0);
            DesignHome.truncate(name);
            if(!wide)name.setMaxWidth(ui.dp(175));
            station.addView(name,new LinearLayout.LayoutParams(wide?0:-2,-2,wide?1:0));
            if(wide)station.addView(ui.text(group.entries().size()+"集",12,colors.muted(),false));
            station.setSelected(active);
            station.setOnClickListener(v -> {
                if (active) return;
                selected = group;
                visibleEpisodes = PAGE_SIZE;
                activity.settings().edit().putString("home_podcast_series", group.id()).apply();
                drawLists(true);
            });
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(wide?-1:-2,-2);
            size.setMargins(0,ui.dp(3),wide?0:ui.dp(9),ui.dp(3));
            stations.addView(station,size);
        }
        wall=new PosterGrid(ui,columns);
        wall.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(v==wall && (b-t!=ob-ot || r-l!=or-ol)) loadVisible();
        });
        episodeArt.clear();
        shown=0;
        syncArtwork();
        LinearLayout page = ui.column();
        names.clear();
        badges.clear();
        if (selected == null) {
            catalog.prepareNeighbors(List.of());
            page.addView(ui.text("暂无节目", 14, colors.muted(), false));
            episodes.show(-1, page, wall, false);
            return;
        }
        LinearLayout heading = ui.row();
        TextView seriesName = ui.text(selected.name(), 18, colors.ink(), true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(seriesName, true);
        DesignHome.truncate(seriesName);
        heading.addView(seriesName, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        heading.addView(ui.text(selected.entries().size() + " 集", 12, colors.muted(), false));
        page.addView(heading);
        ui.spacer(page, 7);
        DesignHome.divider(ui, colors, page);
        page.addView(wall,new LinearLayout.LayoutParams(ShelfUi.MATCH,ShelfUi.WRAP));
        appendPosters();
        int index = series.indexOf(selected);
        episodes.show(index, page, wall, slide);
        PosterGrid target = wall;
        wall.post(() -> {
            if (wall != target || !target.isAttachedToWindow()) return;
            ArrayList<LibraryItem> nearby = new ArrayList<>();
            for (int neighbor : new int[]{index + 1, index - 1}) {
                if (neighbor < 0 || neighbor >= series.size()) continue;
                List<LibraryItem> items = series.get(neighbor).entries();
                nearby.addAll(items.subList(0, Math.min(items.size(), 2 * columns)));
            }
            catalog.prepareNeighbors(nearby);
        });
    }

    private void appendPosters(){
        int end=Math.min(selected.entries().size(),((visibleEpisodes+columns-1)/columns)*columns);
        for(;shown<end;shown++)addPoster(selected.entries().get(shown),shown);
        wall.post(this::loadVisible);
    }
    private void addPoster(LibraryItem item,int index){
        LinearLayout tile=ui.column();
        tile.setGravity(Gravity.TOP);
        FrameLayout frame=new FrameLayout(activity){
            @Override protected void onMeasure(int width,int height){
                int side=MeasureSpec.getSize(width);
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(PosterLayout.height(side,aspect.getOrDefault(item,1f)),MeasureSpec.EXACTLY));
            }
        };
        frame.setBackground(ui.cardShape(colors.selected()));
        frame.setClipToOutline(true);
        ImageView photo=new ImageView(activity);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.graphics.Bitmap cached = artwork(item, false);
        if (cached != null) {
            aspect.put(item, cached.getHeight() / (float) cached.getWidth());
            photo.setImageBitmap(cached);
            photo.setTag(cached);
        } else if (index < 2 * columns) catalog.requestSmallPreview(item);
        frame.addView(photo,new FrameLayout.LayoutParams(-1,-1));
        episodeArt.put(item,photo);
        TextView number=ui.text("EP. "+(index+1),10,0xffffffff,true);
        number.setBackground(ui.rounded(0xb3201d1b,12));
        number.setPadding(ui.dp(7),ui.dp(2),ui.dp(7),ui.dp(2));
        FrameLayout.LayoutParams pos=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START);
        pos.setMargins(ui.dp(12),0,ui.dp(12),ui.dp(11));
        frame.addView(number,pos);
        tile.addView(frame,new LinearLayout.LayoutParams(-1,-2));
        TextView name=ui.text(catalog.smallPreview(item).getTitle(),14,colors.ink(),true);
        name.setSingleLine(false);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(ui.dp(2),ui.dp(6),ui.dp(2),0);
        tile.addView(name,new LinearLayout.LayoutParams(-1,-2));
        names.put(item,name);
        LinearLayout badge=ui.row();
        badge.setPadding(ui.dp(2),ui.dp(3),0,0);
        setProgress(badge,playback.listenedPercent(item));
        badges.put(item,badge);
        tile.addView(badge);
        tile.setTag(R.id.motion_art,photo);
        tile.setTag(R.id.motion_heading,name);
        tile.setTag(R.id.motion_key,item.getUri().toString());
        tile.setOnClickListener(v->activity.openAudioItem(item,v,ui.dp(13)));
        wall.addView(tile);
    }

    void loadVisible(){
        if(viewport==null || wall==null || !wall.isAttachedToWindow() || wall.getWidth()==0 || selected==null)return;
        int top=viewport.getScrollY(), height=viewport.getHeight();
        wall.getDrawingRect(area);
        viewport.offsetDescendantRectToMyCoords(wall,area);
        int origin=area.top;
        if(shown<selected.entries().size() && area.bottom<top+height+ui.dp(250) && !appending){
            appending=true;
            wall.post(()->{
                appending=false;
                if(selected==null || !wall.isAttachedToWindow() || shown>=selected.entries().size())return;
                visibleEpisodes=shown+PAGE_SIZE;
                appendPosters();
            });
        }
        int first=top-origin-height/2,last=first+2*height;
        for(int i=0;i<shown;i++){
            View tile=wall.getChildAt(i);
            LibraryItem item=selected.entries().get(i);
            ImageView photo=episodeArt.get(item);
            if(tile.getBottom()<first || tile.getTop()>last){
                if(photo.getTag()!=null){
                    photo.animate().cancel();
                    photo.setAlpha(1f);
                    photo.setTag(null);
                    photo.setImageDrawable(null);
                }
                continue;
            }
            if(photo.getTag()!=null)continue;
            android.graphics.Bitmap image=artwork(item,false);
            if(image==null){
                if(catalog.missingSmallPreview(item)){
                    if(photo.getDrawable()==null) photo.setImageResource(STATIONS[i%STATIONS.length]);
                } else catalog.requestSmallPreview(item);
            }
            else{
                float ratio=image.getHeight()/(float)image.getWidth();
                Float old=aspect.put(item,ratio);
                photo.setImageBitmap(image);photo.setTag(image);
                if (photo.isShown() && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    photo.setAlpha(0f);
                    photo.animate().alpha(1f).setDuration(125).start();
                }
                if(old==null||old!=ratio)((View)photo.getParent()).requestLayout();
            }
        }
    }

    private void addEpisode(LinearLayout parent, LibraryItem item) {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(8), ui.dp(8), ui.dp(6), ui.dp(8));
        row.setMinimumHeight(ui.dp(56));
        row.setBackground(DesignHome.cardSurface(ui, 0, 0));
        Transitions.attachPress(row, 0.98f);
        TextView play = ui.text("▶", 10, colors.accent(), true);
        play.setBackground(ui.rounded(colors.selected(), 20));
        play.setGravity(Gravity.CENTER);
        row.addView(play, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)));
        LinearLayout words = ui.column();
        words.setPadding(ui.dp(10), 0, ui.dp(8), 0);
        AudiobookCatalog.Preview episode = catalog.smallPreview(item);
        TextView name = ui.text(episode.getTitle(), 13, colors.ink(), true);
        DesignHome.truncate(name);
        words.addView(name);
        TextView byline = ui.text(item.getFolder(), 11, colors.muted(), false);
        DesignHome.truncate(byline);
        words.addView(byline);
        row.addView(words, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        LinearLayout badge = ui.row();
        setProgress(badge, playback.listenedPercent(item));
        row.addView(badge);
        row.setTag(R.id.motion_art, play);
        row.setTag(R.id.motion_heading, name);
        row.setTag(R.id.motion_key, item.getUri().toString());
        row.setOnClickListener(v -> activity.openAudioItem(item, v, ui.dp(9)));
        parent.addView(row);
        DesignHome.divider(ui, colors, parent);
    }

    private void syncProgress() {
        badges.forEach((item, badge) -> setProgress(badge, playback.listenedPercent(item)));
    }

    private void setProgress(LinearLayout badge, Integer percent) {
        if (badge.getChildCount() != 0 && java.util.Objects.equals(badge.getTag(), percent)) return;
        badge.setTag(percent);
        badge.removeAllViews();
        if(percent!=null && percent>0)badge.addView(DesignHome.percentage(ui, colors, percent, "已听"));
        else badge.addView(ui.text("未收听",11,colors.muted(),false));
    }

    private void syncArtwork() {
        android.graphics.Bitmap image = null;
        if (featured != null) {
            image = artwork(featured, true);
            if (image == null) catalog.requestPreview(featured);
        }
        if (poster.getTag() != image) {
            poster.setTag(image);
            poster.setImageBitmap(image);
        }
        // A pending cover is not a missing cover. Reserve its slot through decode.
        boolean fallback = featured == null || (image == null && catalog.missingPreview(featured));
        if (fallback != (coast.getVisibility() == View.VISIBLE)) {
            coast.setVisibility(fallback ? View.VISIBLE : View.INVISIBLE);
            headlineCopy.setPadding(ui.dp(18), 0, ui.dp(fallback ? 18 : 130), 0);
        }
        int index = 0;
        for (var entry : thumbnails.entrySet()) {
            List<LibraryItem> items = entry.getKey().entries();
            LibraryItem representative = items.contains(featured) ? featured : items.get(0);
            android.graphics.Bitmap thumb = artwork(representative, false);
            if (thumb == null) catalog.requestSmallPreview(representative);
            ImageView photo = entry.getValue();
            if (thumb != null) {
                if (photo.getTag() != thumb) photo.setImageBitmap(thumb);
            } else if (catalog.missingSmallPreview(representative) && (photo.getTag() != null || photo.getDrawable() == null)) {
                photo.setImageResource(STATIONS[index % STATIONS.length]);
            } else if (photo.getTag() != null) photo.setImageDrawable(null);
            photo.setTag(thumb);
            index++;
        }
    }

    private android.graphics.Bitmap artwork(LibraryItem item, boolean large) {
        if (item.equals(playback.currentItem()) && playback.getCover() != null) return playback.getCover();
        return (large ? catalog.preview(item) : catalog.smallPreview(item)).getCover();
    }

    private void syncTitles() {
        syncArtwork();
        loadVisible();
        names.forEach((item, label) -> label.setText(catalog.smallPreview(item).getTitle()));
    }

    private void showRecent(View anchor) {
        LinearLayout body = ui.column();
        observeList(body, playback::getRecentEntries, recent -> {
            body.removeAllViews();
            if (recent.isEmpty()) body.addView(ui.text("收听节目后，最近记录会出现在这里。", 14, colors.muted(), false));
            else recent.stream().limit(6).forEach(item -> addEpisode(body, item));
        });
        activity.homeModal("最近收听", body, anchor, colors);
    }

    private void observeList(View owner, java.util.function.Supplier<List<LibraryItem>> source,
                             java.util.function.Consumer<List<LibraryItem>> draw) {
        Runnable update = new Runnable() {
            List<LibraryItem> shown;
            @Override public void run() {
                List<LibraryItem> items = source.get();
                if (items == shown) return;
                shown = items;
                draw.accept(items);
            }
        };
        update.run();
        owner.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { playback.addObserver(update); update.run(); }
            @Override public void onViewDetachedFromWindow(View v) { playback.removeObserver(update); }
        });
    }

    private void search(View anchor) {
        LinearLayout body = ui.column();
        EditText field = activity.paperInput("节目或单集名称", "");
        body.addView(field);
        LinearLayout results = ui.column();
        body.addView(results);
        java.util.function.Consumer<List<LibraryItem>> match = items -> {
            results.removeAllViews();
            String query = field.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (query.isEmpty()) return;
            List<LibraryItem> matched = items.stream().filter(item ->
                    (catalog.smallPreview(item).getTitle() + "\n" + item.getName() + "\n" + item.getFolder())
                            .toLowerCase(Locale.ROOT).contains(query)).limit(80).collect(java.util.stream.Collectors.toList());
            if (matched.isEmpty()) results.addView(ui.text("找不到匹配的节目", 14, colors.muted(), false));
            else matched.forEach(item -> addEpisode(results, item));
        };
        observeList(body, playback::getEntries, match);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                match.accept(playback.getEntries());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        activity.homeModal("搜索播客", body, anchor, colors);
        activity.focusSearch(field);
    }
}
