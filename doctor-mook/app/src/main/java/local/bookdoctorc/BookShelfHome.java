package local.bookdoctorc;

import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class BookShelfHome {
    private static final int PAGE_SIZE = 24;

    private final MainActivity activity;
    private final ShelfUi ui;
    private final Library library;
    private final DesignHome.Palette colors;
    private final LinearLayout categories;
    private final SeriesSlide shelf;
    private final List<Library.Box> boxes;
    private Library.Box selected;
    private boolean list;
    private int limit = PAGE_SIZE;

    BookShelfHome(MainActivity activity, ShelfUi ui, Library library, LinearLayout root) {
        this.activity = activity;
        this.ui = ui;
        this.library = library;
        colors = DesignHome.books(ui.dark);
        boxes = library.boxes();
        long category = activity.settings().getLong("home_category", 0L);
        selected = boxes.stream().filter(box -> box.id() == category).findFirst()
                .orElse(boxes.isEmpty() ? null : boxes.get(0));
        list = activity.settings().getBoolean("home_book_list", false);
        boolean wide = TabletLayout.wide(ui);
        FrameLayout hero = DesignHome.hero(ui, R.drawable.mook_books_hero, wide ? 156 : 168, .68f, 0xe219332e);
        LinearLayout copy = DesignHome.heroText(ui, hero, wide ? 34 : 20);
        copy.addView(ui.text("已收藏" + library.bookCount() + "本书", 12, 0xffd7e5f5, true));
        LocalDate today = LocalDate.now();
        long minutes = library.dailyTotals(today.toString(), today.plusDays(1).toString(), false)
                .getOrDefault(today.toString(), 0L) / 60_000;
        String statistic = "今日阅读 " + minutes + " 分钟";
        SpannableString decorated = new SpannableString(statistic);
        decorated.setSpan(new ForegroundColorSpan(0xffa2f1cd), statistic.indexOf(Long.toString(minutes)), statistic.indexOf(Long.toString(minutes)) + Long.toString(minutes).length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView title = ui.text("", wide ? 34 : 26, 0xfffffaf3, true);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        title.setText(decorated);
        copy.addView(title);
        ui.spacer(copy, 9);
        TextView recent = DesignHome.action(ui, "最近阅读  ›", 0xff174839, 0xffe0f3e9, 20, this::showRecent);
        copy.addView(recent, new LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP));
        root.addView(hero);

        ui.spacer(root, 12);
        HorizontalScrollView rail = new HorizontalScrollView(activity);
        rail.setHorizontalScrollBarEnabled(false);
        categories = ui.row();
        rail.addView(categories, new HorizontalScrollView.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP));
        root.addView(rail);

        if (boxes.isEmpty()) {
            shelf = null;
            TextView empty = ui.text("到「我的」导入TXT或EPUB", 14, colors.muted(), false);
            empty.setPadding(0, ui.dp(16), 0, ui.dp(12));
            root.addView(empty);
            return;
        }

        ui.spacer(root, 8);
        shelf = new SeriesSlide(ui);
        root.addView(shelf, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
        draw(false);
    }

    private void draw(boolean animate) {
        categories.removeAllViews();
        for (Library.Box box : boxes) {
            boolean current = box.id() == selected.id();
            TextView chip = DesignHome.action(ui, box.name(), current ? colors.accent() : colors.ink(),
                    current ? colors.selected() : colors.paper(), 20, v -> {
                        if (selected.id() == box.id()) return;
                        selected = box;
                        limit = PAGE_SIZE;
                        activity.settings().edit().putLong("home_category", box.id()).apply();
                        draw(true);
                    });
            chip.setSelected(current);
            chip.setOnLongClickListener(view -> { activity.homeCategoryMenu(box, view); return true; });
            LinearLayout.LayoutParams chipSize = new LinearLayout.LayoutParams(ShelfUi.WRAP, ShelfUi.WRAP);
            chipSize.rightMargin = ui.dp(7);
            categories.addView(chip, chipSize);
        }
        List<Library.Book> books = library.books(selected);
        LinearLayout page = ui.column();
        LinearLayout tools = ui.row();
        TextView heading = ui.text(selected.name(), TabletLayout.wide(ui) ? 28 : 21, colors.ink(), true);
        heading.setTypeface(Typeface.create("serif", Typeface.BOLD));
        DesignHome.truncate(heading);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
        tools.addView(heading, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        TextView total = ui.text(books.size() + " 本", 12, colors.muted(), false);
        total.setPadding(0, 0, ui.dp(7), 0);
        tools.addView(total);
        TextView sort = DesignHome.action(ui, "排序", colors.accent(), colors.paper(), 8,
                anchor -> activity.sortHomeBooks(selected, anchor));
        tools.addView(sort);
        ImageToggle toggle = new ImageToggle();
        tools.addView(toggle.view);
        page.addView(tools);
        ui.spacer(page, 9);
        LinearLayout contents = ui.column();
        page.addView(contents, new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
        int count = Math.min(books.size(), limit);
        if (books.isEmpty()) contents.addView(ui.text("这个分类还没有图书", 14, colors.muted(), false));
        else addBooks(contents, books.subList(0, count), list ? 1 : TabletLayout.wide(ui) ? 6 : 2, list);
        if (count < books.size()) {
            TextView more = DesignHome.action(ui, "加载更多", colors.accent(), colors.paper(), 8, v -> {
                limit += PAGE_SIZE;
                draw(false);
            });
            contents.addView(more);
        }
        shelf.show(boxes.indexOf(selected) * 2 + (list ? 1 : 0), page, contents, animate);
    }

    private void addBooks(LinearLayout parent, List<Library.Book> books, int columns, boolean rows) {
        for (int start = 0; start < books.size(); start += columns) {
            LinearLayout row = ui.row();
            row.setGravity(Gravity.TOP);
            for (int col = 0; col < columns; col++) {
                int i = start + col;
                LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1);
                if (col < columns - 1) slot.rightMargin = ui.dp(12);
                row.addView(i < books.size() ? book(books.get(i), rows) : new View(activity), slot);
            }
            LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP);
            line.bottomMargin = ui.dp(rows ? 7 : 17);
            parent.addView(row, line);
        }
    }

    private View book(Library.Book book, boolean row) {
        LinearLayout card = row ? ui.row() : ui.column();
        FrameLayout size = new FrameLayout(activity) {
            @Override protected void onMeasure(int width, int height) {
                int w = MeasureSpec.getSize(width);
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(ui.coverHeight(w), MeasureSpec.EXACTLY));
            }
        };
        View cover = ui.bookCover(book, library.cover(book), v -> activity.readHomeBook(book, v),
                v -> activity.homeBookMenu(book, v));
        size.addView(cover, new FrameLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.MATCH));
        size.setTag(R.id.motion_key, "cover/" + book.id());
        size.setElevation(ui.dp(3));
        card.addView(size, new LinearLayout.LayoutParams(row ? ui.dp(42) : ShelfUi.MATCH, ShelfUi.WRAP));
        LinearLayout words = ui.column();
        if (row) words.setPadding(ui.dp(12), 0, 0, 0);
        else words.setPadding(0, ui.dp(7), 0, 0);
        card.addView(words, row ? new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1)
                : new LinearLayout.LayoutParams(ShelfUi.MATCH, ShelfUi.WRAP));
        TextView title = ui.text(book.title(), 14, colors.ink(), true);
        title.setTag(R.id.motion_key, "title/" + book.id());
        DesignHome.truncate(title);
        words.addView(title);
        LinearLayout meta = ui.row();
        TextView author = ui.text(book.author(), 11, colors.muted(), false);
        DesignHome.truncate(author);
        meta.addView(author, new LinearLayout.LayoutParams(0, ShelfUi.WRAP, 1));
        TextView format = ui.text(book.epub() ? "EPUB" : "TXT", 10, colors.muted(), false);
        format.setPadding(0, 0, ui.dp(5), 0);
        meta.addView(format);
        LinearLayout progress = ui.row();
        meta.addView(progress);
        Integer percent = activity.homeBookProgress(book, result -> {
            progress.removeAllViews();
            progress.addView(DesignHome.percentage(ui, colors, result, "已读"));
        });
        progress.addView(DesignHome.percentage(ui, colors, percent, "已读"));
        meta.setTag(R.id.motion_key, "meta/" + book.id());
        words.addView(meta);
        card.setOnClickListener(v -> activity.readHomeBook(book, cover));
        card.setOnLongClickListener(v -> { activity.homeBookMenu(book, cover); return true; });
        if (row) {
            card.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
            card.setBackground(DesignHome.cardSurface(ui, colors.paper(), colors.rule()));
            Transitions.attachPress(card, 0.98f);
        }
        return card;
    }

    private void showRecent(View anchor) {
        List<Library.Book> recent = new ArrayList<>(library.recent());
        recent.sort(Comparator.comparingLong(Library.Book::readAt).reversed());
        if (recent.size() > 6) recent.subList(6, recent.size()).clear();
        LinearLayout body = ui.column();
        if (recent.isEmpty()) {
            body.addView(ui.text("开始阅读后，最近读过的书会出现在这里。", 14, colors.muted(), false));
        } else {
            FrameLayout hero = DesignHome.hero(ui, R.drawable.mook_books_hero, 98, .64f, 0xdf223852);
            LinearLayout words = DesignHome.heroText(ui, hero, 15);
            words.addView(ui.text("最近读过的书", 20, 0xfffffaf3, true));
            words.addView(ui.text(recent.size() + " 本 · 按最近阅读排序", 12, 0xffdbe6f3, false));
            body.addView(hero);
            ui.spacer(body, 14);
            addBooks(body, recent, 3, false);
        }
        activity.homeModal("最近阅读", body, anchor, colors);
    }

    private final class ImageToggle {
        final TextView view = DesignHome.action(ui, list ? "▤" : "⊞", colors.accent(), colors.selected(), 8, v -> {
            list = !list;
            activity.settings().edit().putBoolean("home_book_list", list).apply();
            TextView button = (TextView) v;
            button.setText(list ? "▤" : "⊞");
            button.setContentDescription(list ? "切换封面网格" : "切换列表");
            draw(true);
        });

        ImageToggle() {
            view.setContentDescription(list ? "切换封面网格" : "切换列表");
            view.setTextSize(18);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ui.dp(42), ShelfUi.WRAP);
            size.leftMargin = ui.dp(5);
            view.setLayoutParams(size);
        }
    }
}
