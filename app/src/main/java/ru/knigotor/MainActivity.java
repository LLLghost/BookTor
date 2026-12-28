package ru.knigotor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import ru.knigotor.core.Fb2Converter;
import ru.knigotor.core.Fb2Metadata;
import ru.knigotor.core.Inpx;
import ru.knigotor.core.MagnetMetadata;
import ru.knigotor.core.TorrentCollectionImport;
import ru.knigotor.core.SeriesOrder;
import ru.knigotor.core.TorrentMeta;
import ru.knigotor.core.TorrentRanges;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.StandardCopyOption;
import static ru.knigotor.UiLanguage.text;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int PICK_TORRENT = 101;
    private static final int PICK_INDEX = 102;
    private static final int PICK_FB2 = 103;
    private static final int SAVE_DOCUMENT = 104;
    private static final int PICK_SOURCE_PART = 105;
    private static final int PICK_RATING_PACK = 106;
    private static final int TAB_CATALOG = 0;
    private static final int TAB_DISCOVER = 1;
    private static final int TAB_SHELF = 2;
    private static final int PAGE_SETTINGS = 1;
    private static final int PAGE_SOURCES = 2;
    private static final String LIST_RATINGS = "online-list-ratings";
    private static final long RATING_RECHECK = 30L * 24 * 60 * 60 * 1000;
    private static final long UNRATED_RECHECK = 7L * 24 * 60 * 60 * 1000;
    private static final long MAX_INDEX_BYTES = 256L * 1024 * 1024;
    private static final long ANNOTATION_DEADLINE_MILLIS = 19_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CatalogWorkers workers = new CatalogWorkers();
    private final CatalogPager pager = new CatalogPager(workers.searches, this::post);
    private BookTransfers transfers;
    private BookAnnotations annotations;
    private final java.util.concurrent.atomic.AtomicInteger offlineRatingGeneration =
            new java.util.concurrent.atomic.AtomicInteger();
    private final ArrayList<Inpx.Book> books = new ArrayList<>();
    private final Map<Inpx.Book, CatalogSearch.Hit> bookHits = new IdentityHashMap<>();
    private final List<BookCovers.Request> discoveryCovers = new ArrayList<>();
    private final Runnable searchDebounce = this::loadPage;
    private final Runnable indexingChanged = this::refreshCatalogues;
    private final Runnable backgroundRatingsChanged = this::refreshRatingList;

    private Appearance appearance;
    private SharedPreferences preferences;
    private SourceRegistry sourceRegistry;
    private AutomaticIndex automaticIndex;
    private TorrentLibrary library;
    private String nextPartSource;
    private BookDetailsStore bookDetails;
    private List<IndexedSource> indexedSources = Collections.emptyList();
    private String scopeId;
    private volatile int catalogRefreshGeneration;
    private volatile int cardRequest;
    private long catalogSize;
    private Task running;
    private Task annotationTask;
    private File pendingFile;
    private Format pendingFormat;
    private String pendingName;
    private String pendingMime;
    private CoverIdentity pendingCover;
    private int tab = TAB_CATALOG;
    private int auxiliaryPage;
    private int sourcesBack;
    private int discoveryMedia;
    private volatile int discoveryRequest;
    private int mediaFilter;
    private Uri lastBook;
    private String lastMime;
    private String query = "";
    private String discoveryQuery = "";
    private String authorFilter = "";
    private String catalogQuery = "";
    private final CatalogHistory history = new CatalogHistory();
    private int restoreCatalogFirst = -1;
    private int restoreCatalogTop;
    private int restoreDiscoveryScroll = -1;
    private String filterLanguage = "";
    private String filterGenre = "";
    private Set<String> excludedGenres = Collections.emptySet();
    private int sortOrder;
    private boolean restoringLibrary;
    private boolean pendingAppearanceChange;
    private boolean pendingLaunchTorrent;
    private BookCardDialog bookCard;
    private AlertDialog discoveryList;
    private Dialog sourcePicker;
    private SourcesScreen sourcesScreen;
    private ShelfScreen shelfScreen;

    private LinearLayout root;
    private LinearLayout mainHeader;
    private LinearLayout auxiliaryPane;
    private LinearLayout catalogPane;
    private LinearLayout navigation;
    private ScrollView collectionPane;
    private TextView topTitle;
    private Button currentSource;
    private Button mediaButton;
    private LinearLayout statusPanel;
    private LinearLayout statusActions;
    private ScrollView emptyPanel;
    private LinearLayout emptyContent;
    private ImageView emptyIcon;
    private Button emptyPrimary;
    private Button emptySecondary;
    private TextView emptyTitle;
    private TextView emptyDetail;
    private TextView sourceLabel;
    private TextView indexingLabel;
    private TextView statusLabel;
    private EditText search;
    private EditText discoveryInput;
    private LinearLayout catalogSearchBar;
    private Button backToCatalog;
    private Button filtersButton;
    private ImageButton randomButton;
    private ImageButton addSourceButton;
    private LinearLayout ratingActions;
    private Button ratingsButton;
    private Button reorderRatings;
    private final Runnable syncScores = this::readVisibleScores;
    private boolean readingScores;
    private boolean scoresPending;
    private java.util.concurrent.Future<?> listRatingTask;
    private int listRatingGeneration;
    private boolean ratingPassPending = true;
    private boolean catalogScrolling;
    private volatile boolean catalogStarted;
    private final Runnable autoRatings = () -> loadRatings(false);
    private LinearLayout browseActions;
    private HorizontalScrollView filterStrip;
    private TextView activeFilters;
    private ImageButton menu;
    private boolean keyboardVisible;
    private int legacyVisibleWidth, legacyFullHeight;
    private final Rect legacyVisibleFrame = new Rect();
    private final ViewTreeObserver.OnGlobalLayoutListener legacyInsets = this::updateLegacyKeyboard;
    private ListView list;
    private ProgressBar progress;
    private BookAdapter adapter;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(UiLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        appearance = Appearance.resolve(this);
        setTheme(appearance.theme);
        super.onCreate(state);
        preferences = getSharedPreferences("library", MODE_PRIVATE);
        String legacyKey = preferences.getString("database-v1-source", null);
        if (legacyKey == null && !preferences.contains("active-source-v2")) {
            legacyKey = preferences.getString("source", null);
            if (legacyKey != null) preferences.edit().putString("database-v1-source", legacyKey).apply();
        }
        sourceRegistry = SourceRegistry.get(this);
        automaticIndex = AutomaticIndex.get(this);
        bookDetails = BookDetailsStore.get(this);
        transfers = new BookTransfers(getCacheDir(), torrentFolder(), sourceRegistry, automaticIndex,
                bookDetails, () -> post(this::refreshCatalogues));
        annotations = new BookAnnotations(bookDetails, transfers, this::database);
        shelfScreen = new ShelfScreen(this, appearance, this::openFile, () -> goCatalog(null, 0, null, null, false));
        filterLanguage = preferences.getString("filter-language", "");
        filterGenre = preferences.getString("filter-genre", "");
        excludedGenres = new LinkedHashSet<>(preferences.getStringSet("filter-genre-excluded", Collections.emptySet()));
        sortOrder = preferences.getInt("sort-order", CatalogDb.ORDER_DEFAULT);
        if (state != null) {
            query = state.getString("query", "");
            discoveryQuery = state.getString("discoveryQuery", "");
            authorFilter = state.getString("author", "");
            catalogQuery = state.getString("catalogQuery", "");
            history.restore(state);
            tab = state.getInt("tab", TAB_CATALOG);
            auxiliaryPage = state.getInt("auxiliaryPage");
            sourcesBack = state.getInt("sourcesBack");
            discoveryMedia = state.getInt("discoveryMedia");
            mediaFilter = state.getInt("mediaFilter");
            filterLanguage = state.getString("navFilterLanguage", filterLanguage);
            filterGenre = state.getString("navFilterGenre", filterGenre);
            ArrayList<String> savedExclusions = state.getStringArrayList("navExcludedGenres");
            if (savedExclusions != null) excludedGenres = new LinkedHashSet<>(savedExclusions);
            sortOrder = state.getInt("navSortOrder", sortOrder);
            nextPartSource = state.getString("nextPartSource");
            scopeId = state.getString("scopeId");
            String path = state.getString("pendingFile");
            String format = state.getString("pendingFormat");
            if (path != null && format != null) {
                File file = new File(path);
                if (file.isFile()) {
                    pendingFile = file;
                    pendingName = state.getString("pendingName");
                    pendingFormat = Format.valueOf(format);
                    pendingMime = state.getString("pendingMime", pendingFormat.mime);
                    String coverTitle = state.getString("pendingCoverTitle");
                    if (coverTitle != null) pendingCover = new CoverIdentity(coverTitle,
                            state.getString("pendingCoverAuthor", ""), state.getString("pendingCoverLanguage", ""),
                            state.getString("pendingWorkKey", ""), state.getString("pendingGenres", ""));
                }
            }
        }
        buildView();
        updateBrowseControls();
        BackgroundRatings.addListener(backgroundRatingsChanged);
        restoreLibrary();
        BackgroundRatings.reconcile(this);
        RatingsPackJobService.schedule(this);
        pendingLaunchTorrent = state == null;
    }

    @Override
    protected void onStart() {
        super.onStart();
        automaticIndex.activityStarted(this);
        catalogStarted = true;
        scheduleScoreSync();
        scheduleListRatings();
        if (pendingLaunchTorrent) {
            pendingLaunchTorrent = false;
            openTorrentIntent(getIntent());
        }
    }

    @Override
    protected void onStop() {
        catalogStarted = false;
        main.removeCallbacks(syncScores);
        stopListRatings();
        automaticIndex.activityStopped(this);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (auxiliaryPage == 0 && tab == TAB_SHELF && collectionPane != null) showShelf();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openTorrentIntent(intent);
    }

    private boolean openTorrentIntent(Intent intent) {
        Uri uri = intent.getData();
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || uri == null
                || !"content".equals(uri.getScheme())) return false;
        if (running == null && pendingFile == null) {
            importBundle(uri, null);
        } else {
            android.widget.Toast.makeText(this, text(R.string.main_wait_for_the_current_operation_to_finish),
                    android.widget.Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private void restoreLibrary() {
        restoringLibrary = true;
        automaticIndex.addListener(indexingChanged);
        showResults();
        workers.searches.execute(() -> {
            try {
                String old = preferences.getString("database-v1-source", null);
                if (old != null && old.matches("[a-f0-9]{40}")) {
                    File file = new File(torrentFolder(), old + ".torrent");
                    if (sourceRegistry.find(old) == null && !preferences.getBoolean("automatic-index-v21-migrated", false)
                            && file.isFile()) sourceRegistry.addLegacy(old, TorrentMeta.load(file).name);
                }
                if (!preferences.getBoolean("automatic-index-v21-migrated", false)) {
                    preferences.edit().putBoolean("automatic-index-v21-migrated", true).apply();
                }
                automaticIndex.resume();
            } catch (Exception error) {
                Log.e("KnigoTorrent", "Restore sources", error);
            }
            post(this::refreshCatalogues);
        });
    }

    private CatalogDb database(String key) {
        return CatalogStores.open(this, key);
    }

    private File torrentFolder() {
        return new File(getFilesDir(), "torrent");
    }

    private static final class IndexedSource {
        final SourceRegistry.Source source;
        final CatalogSearch.Source searchable;
        final long count;

        IndexedSource(SourceRegistry.Source source, String key, CatalogDb db, long count) {
            this.source = source;
            searchable = new CatalogSearch.Source(source.id, key, db);
            this.count = count;
        }
    }

    private List<CatalogSearch.Source> searchSources() {
        List<CatalogSearch.Source> result = new ArrayList<>();
        for (IndexedSource entry : indexedSources) {
            if (scopeId == null || scopeId.equals(entry.source.id)) result.add(entry.searchable);
        }
        return result;
    }

    private List<CatalogSearch.Source> allSearchSources() {
        List<CatalogSearch.Source> result = new ArrayList<>();
        for (IndexedSource entry : indexedSources) result.add(entry.searchable);
        return result;
    }

    private void refreshCatalogues() {
        updateIndexingLabel();
        int generation = ++catalogRefreshGeneration;
        workers.searches.execute(() -> {
            if (generation != catalogRefreshGeneration) return;
            List<IndexedSource> ready = new ArrayList<>();
            Set<String> keys = new LinkedHashSet<>();
            for (SourceRegistry.Source entry : sourceRegistry.all()) {
                if (generation != catalogRefreshGeneration) return;
                if (entry.opds() || entry.parts.isEmpty()) continue;
                String key = CatalogStores.indexedKey(this, entry);
                if (key == null || keys.contains(key)) continue;
                try {
                    CatalogDb db = database(key);
                    long count = db.count(key);
                    if (count > 0) {
                        ready.add(new IndexedSource(entry, key, db, count));
                        keys.add(key);
                    }
                } catch (RuntimeException error) {
                    Log.w("KnigoTorrent", "Read source catalogue", error);
                }
            }
            post(() -> {
                if (generation != catalogRefreshGeneration) return;
                restoringLibrary = false;
                if (sameCatalogues(ready)) {
                    updateIndexingLabel();
                    showResults();
                } else setIndexedSources(ready);
                scheduleOfflineRatings();
            });
        });
    }

    private void scheduleOfflineRatings() {
        if (isDestroyed() || indexedSources.isEmpty()
                || (running != null && running.importingRatings)) return;
        List<CatalogSearch.Source> sources = allSearchSources();
        int generation = offlineRatingGeneration.incrementAndGet();
        workers.offlineRatingRequests.execute(() -> {
            if (generation != offlineRatingGeneration.get()) return;
            OpenLibraryRatings data = OpenLibraryRatings.get(this);
            try {
                boolean starter = data.current() == null;
                long updated = 0;
                for (CatalogSearch.Source source : sources) {
                    if (Thread.currentThread().isInterrupted()) break;
                    // Allow a started scan to complete even if an indexing status event changes the generation.
                    updated += starter ? data.applyStarter(source.database, source.sourceKey)
                            : data.applyTo(source.database, source.sourceKey, () -> true, n -> {}).matched;
                }
                if (updated > 0) refreshRatingList();
            } catch (IOException | RuntimeException unavailable) {
                Log.w("Booktor", "Could not apply the local ratings snapshot", unavailable);
            }
        });
    }

    private boolean sameCatalogues(List<IndexedSource> entries) {
        if (entries.size() != indexedSources.size()) return false;
        for (int i = 0; i < entries.size(); i++) {
            IndexedSource before = indexedSources.get(i);
            IndexedSource after = entries.get(i);
            if (before.count != after.count || !before.source.id.equals(after.source.id)
                    || !before.searchable.sourceKey.equals(after.searchable.sourceKey)) return false;
        }
        return true;
    }

    private void setIndexedSources(List<IndexedSource> entries) {
        stopListRatings();
        indexedSources = entries;
        countActiveCatalogues();
        updateBrowseControls();
        updateIndexingLabel();
        resetSearchPreservingPosition();
        if (tab != TAB_CATALOG) updateTab();
    }

    private void countActiveCatalogues() {
        catalogSize = 0;
        for (IndexedSource entry : indexedSources) {
            if (scopeId == null || scopeId.equals(entry.source.id)) catalogSize += entry.count;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("query", query);
        state.putString("discoveryQuery", discoveryQuery);
        state.putString("author", authorFilter);
        state.putString("catalogQuery", catalogQuery);
        history.save(state);
        state.putInt("tab", tab);
        state.putInt("auxiliaryPage", auxiliaryPage);
        state.putInt("sourcesBack", sourcesBack);
        state.putInt("discoveryMedia", discoveryMedia);
        state.putInt("mediaFilter", mediaFilter);
        state.putString("navFilterLanguage", filterLanguage);
        state.putString("navFilterGenre", filterGenre);
        state.putStringArrayList("navExcludedGenres", new ArrayList<>(excludedGenres));
        state.putInt("navSortOrder", sortOrder);
        state.putString("nextPartSource", nextPartSource);
        state.putString("scopeId", scopeId);
        if (pendingFile != null && pendingFormat != null) {
            state.putString("pendingFile", pendingFile.getAbsolutePath());
            state.putString("pendingName", pendingName);
            state.putString("pendingFormat", pendingFormat.name());
            state.putString("pendingMime", pendingMime);
            if (pendingCover != null) {
                state.putString("pendingCoverTitle", pendingCover.title);
                state.putString("pendingCoverAuthor", pendingCover.author);
                state.putString("pendingCoverLanguage", pendingCover.language);
                state.putString("pendingWorkKey", pendingCover.workKey);
                state.putString("pendingGenres", pendingCover.genres);
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (appearance.dark != Appearance.resolve(this).dark) {
            if (running == null && pendingFile == null) recreate();
            else pendingAppearanceChange = true;
        } else {
            pendingAppearanceChange = false;
        }
    }

    @Override
    public void onBackPressed() {
        if (auxiliaryPage != 0) {
            closeAuxiliary();
        } else if (tab == TAB_CATALOG && (history.hasParent() || !authorFilter.isEmpty())) {
            leaveAuthor();
        } else if (tab != TAB_CATALOG) {
            tab = TAB_CATALOG;
            updateTab();
        } else if (!query.isEmpty()) {
            dismissKeyboard();
            search.setText("");
            resetSearch(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT < 30 && root != null && root.getViewTreeObserver().isAlive()) {
            root.getViewTreeObserver().removeOnGlobalLayoutListener(legacyInsets);
        }
        if (bookCard != null) bookCard.close();
        if (discoveryList != null) discoveryList.dismiss();
        if (sourcePicker != null) sourcePicker.dismiss();
        cancelDiscoveryCovers();
        for (int i = 0; list != null && i < list.getChildCount(); i++) {
            Object tag = list.getChildAt(i).getTag();
            if (tag instanceof BookRow) ((BookRow) tag).cancel();
        }
        shelfScreen.close();
        cancelAnnotationTask();
        if (running != null) running.cancel();
        automaticIndex.removeListener(indexingChanged);
        BackgroundRatings.removeListener(backgroundRatingsChanged);
        main.removeCallbacks(searchDebounce);
        main.removeCallbacks(syncScores);
        pager.reset(false);
        workers.close();
        super.onDestroy();
    }

    private void buildView() {
        root = vertical();
        root.setBackgroundColor(appearance.background);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                Insets system = windowInsets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets keyboard = windowInsets.getInsets(WindowInsets.Type.ime());
                view.setPadding(system.left, system.top, system.right, Math.max(system.bottom, keyboard.bottom));
                setKeyboardVisible(windowInsets.isVisible(WindowInsets.Type.ime()));
                return windowInsets;
            });
        }
        setContentView(root);
        if (Build.VERSION.SDK_INT < 30) root.getViewTreeObserver().addOnGlobalLayoutListener(legacyInsets);

        mainHeader = horizontal();
        mainHeader.setGravity(Gravity.CENTER_VERTICAL);
        mainHeader.setPadding(dp(16), dp(8), dp(12), dp(6));
        LinearLayout titles = vertical();
        topTitle = label(text(R.string.main_catalog), 27, appearance.ink, false);
        topTitle.setTypeface(Appearance.serif());
        topTitle.setLetterSpacing(-0.035f);
        if (Build.VERSION.SDK_INT >= 28) topTitle.setAccessibilityHeading(true);
        titles.addView(topTitle);
        sourceLabel = label("", 13, appearance.muted, false);
        sourceLabel.setMaxLines(2);
        sourceLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addTop(titles, sourceLabel, 2);
        mainHeader.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        addSourceButton = iconButton(R.drawable.ic_ui_add, text(R.string.main_add_a_source), true);
        addSourceButton.setOnClickListener(view -> showAddSource());
        mainHeader.addView(addSourceButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
        menu = iconButton(R.drawable.ic_ui_settings, text(R.string.main_settings), false);
        menu.setOnClickListener(this::showMenu);
        mainHeader.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(mainHeader);

        catalogPane = vertical();
        LinearLayout controls = vertical();
        controls.setPadding(dp(16), dp(4), dp(16), dp(7));
        backToCatalog = button(text(R.string.main_catalog_4), false);
        backToCatalog.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        backToCatalog.setContentDescription(text(R.string.main_back_to_catalog));
        backToCatalog.setOnClickListener(view -> leaveAuthor());
        backToCatalog.setMinHeight(dp(48));
        controls.addView(backToCatalog, new LinearLayout.LayoutParams(-2, -2));

        search = searchInput();
        ImageButton clear = iconButton(R.drawable.ic_ui_close, text(R.string.main_clear_search), false);
        clear.setOnClickListener(view -> search.setText(""));
        clear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
        catalogSearchBar = searchBar(search, clear);
        addTop(controls, catalogSearchBar, 2);
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                query = text.toString();
                resetSearch(true);
            }
            @Override public void afterTextChanged(Editable text) {
                clear.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
            }
        });
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) {
                if (event == null || event.getKeyCode() != android.view.KeyEvent.KEYCODE_ENTER) return false;
                if (event.getAction() != android.view.KeyEvent.ACTION_UP) return true;
            }
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(search.getWindowToken(), 0);
            resetSearch(false);
            return true;
        });
        browseActions = horizontal();
        browseActions.setGravity(Gravity.CENTER_VERTICAL);
        filtersButton = chip(text(R.string.main_filters), false);
        filtersButton.setOnClickListener(view -> showFilters());
        currentSource = chip(text(R.string.main_sources), false);
        currentSource.setOnClickListener(view -> chooseSearchScope());
        mediaButton = chip(text(R.string.main_format), false);
        mediaButton.setOnClickListener(view -> pickMedia());
        addBrowseButton(filtersButton);
        addBrowseButton(mediaButton);
        addBrowseButton(currentSource);
        randomButton = iconButton(R.drawable.ic_ui_dice, text(R.string.main_random_book), false);
        randomButton.setOnClickListener(view -> findRandom());
        LinearLayout.LayoutParams randomSpace = new LinearLayout.LayoutParams(dp(48), dp(48));
        randomSpace.setMarginStart(dp(4));
        browseActions.addView(randomButton, randomSpace);
        filterStrip = horizontalStrip(browseActions);
        filterStrip.setFillViewport(true);
        addTop(controls, filterStrip, 8);
        activeFilters = label("", 13, appearance.muted, false);
        activeFilters.setMaxLines(2);
        activeFilters.setEllipsize(android.text.TextUtils.TruncateAt.END);
        activeFilters.setPadding(dp(2), 0, dp(2), 0);
        addTop(controls, activeFilters, 4);
        ratingsButton = button(text(R.string.main_refresh_ratings_in_this_list), false);
        ratingActions = horizontal();
        reorderRatings = button(text(R.string.main_reorder_ratings), false);
        reorderRatings.setOnClickListener(view -> {
            if (!showingRatings() || running != null) return;
            // Keep the old page visible until the explicitly requested order is ready.
            restoreCatalogFirst = -1;
            pager.reset(catalogSize > 0);
            loadPage(true);
        });
        for (Button action : new Button[]{ratingsButton, reorderRatings}) {
            action.setMaxLines(2);
            action.setPadding(dp(4), 0, dp(4), 0);
            int height = Math.max(dp(48), action.getLineHeight() * 2 + dp(8));
            ratingActions.addView(action, new LinearLayout.LayoutParams(0, height, 1));
        }
        ratingsButton.setOnClickListener(view -> {
            if (listRatingTask == null) loadRatings(true);
            else {
                stopListRatings();
                ratingPassPending = false;
                scheduleScoreSync();
            }
        });
        addTop(controls, ratingActions, 3);
        catalogPane.addView(controls);

        statusPanel = vertical();
        statusPanel.setPadding(dp(14), dp(10), dp(14), dp(8));
        statusPanel.setBackground(round(appearance.soft, 14, 0));
        statusLabel = label("", 14, appearance.ink, false);
        statusPanel.addView(statusLabel);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(appearance.accent));
        addTop(statusPanel, progress, 6);
        statusActions = horizontal();
        statusPanel.addView(statusActions);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.setMargins(dp(20), dp(4), dp(20), dp(4));
        root.addView(statusPanel, statusParams);
        statusPanel.setVisibility(View.GONE);

        indexingLabel = label("", 13, appearance.accent, true);
        indexingLabel.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        indexingLabel.setPadding(dp(14), dp(10), dp(14), dp(10));
        indexingLabel.setBackground(round(appearance.soft, 14, 0));
        indexingLabel.setLineSpacing(dp(2), 1f);
        indexingLabel.setMinHeight(dp(48));
        indexingLabel.setOnClickListener(view -> showSources());
        LinearLayout.LayoutParams indexingSpace = new LinearLayout.LayoutParams(-1, -2);
        indexingSpace.setMargins(dp(16), dp(4), dp(16), dp(4));
        root.addView(indexingLabel, 1, indexingSpace);
        indexingLabel.setVisibility(View.GONE);

        list = new ListView(this);
        list.setDivider(new ColorDrawable(appearance.surfaceOutline));
        list.setDividerHeight(dp(1));
        list.setItemsCanFocus(false);
        list.setPadding(dp(20), dp(5), dp(20), dp(8));
        list.setClipToPadding(false);
        catalogPreviews = query.isEmpty() ? BookCovers.get(this).catalogPreviews() : BookCovers.get(this).searchPreviews();
        adapter = new BookAdapter();
        list.setAdapter(adapter);
        list.setRecyclerListener(row -> {
            if (row.getTag() instanceof BookRow) ((BookRow) row.getTag()).cancel();
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < books.size()) chooseDownload(books.get(position));
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                catalogScrolling = state != SCROLL_STATE_IDLE;
                if (catalogScrolling) main.removeCallbacks(autoRatings);
                else {
                    ratingPassPending = true;
                    scheduleScoreSync();
                    scheduleListRatings();
                }
            }
            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                if (visible > 0 && first + visible >= total - 8 && !books.isEmpty()) loadPage();
            }
        });
        catalogPane.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        emptyPanel = new ScrollView(this);
        emptyPanel.setFillViewport(true);
        emptyContent = vertical();
        emptyContent.setGravity(Gravity.CENTER);
        emptyIcon = icon(R.drawable.ic_book, appearance.accent);
        emptyIcon.setPadding(dp(14), dp(14), dp(14), dp(14));
        emptyIcon.setBackground(round(appearance.soft, 18, 0));
        emptyContent.addView(emptyIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
        emptyTitle = label("", 23, appearance.ink, true);
        emptyTitle.setGravity(Gravity.CENTER);
        if (Build.VERSION.SDK_INT >= 28) emptyTitle.setAccessibilityHeading(true);
        addTop(emptyContent, emptyTitle, 12);
        emptyDetail = label("", 15, appearance.muted, false);
        emptyDetail.setGravity(Gravity.CENTER);
        emptyDetail.setLineSpacing(dp(2), 1f);
        addTop(emptyContent, emptyDetail, 7);
        emptyPrimary = button("", true);
        emptyPrimary.setMinHeight(dp(48));
        addTop(emptyContent, emptyPrimary, 16);
        emptySecondary = button("", false);
        emptySecondary.setMinHeight(dp(48));
        addTop(emptyContent, emptySecondary, 4);
        emptyPanel.addView(emptyContent, new ScrollView.LayoutParams(-1, -2));
        updateEmptyViewport();
        catalogPane.addView(emptyPanel, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(catalogPane, new LinearLayout.LayoutParams(-1, 0, 1));
        collectionPane = new ScrollView(this);
        collectionPane.setFillViewport(true);
        root.addView(collectionPane, new LinearLayout.LayoutParams(-1, 0, 1));
        auxiliaryPane = vertical();
        auxiliaryPane.setVisibility(View.GONE);
        root.addView(auxiliaryPane, new LinearLayout.LayoutParams(-1, 0, 1));
        navigation = horizontal();
        navigation.setBackgroundColor(appearance.card);
        navigation.setPadding(dp(8), dp(3), dp(8), dp(4));
        root.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
        updateTab();
        root.setFocusableInTouchMode(true);
        root.requestFocus();
    }

    private void setKeyboardVisible(boolean visible) {
        if (keyboardVisible == visible) return;
        keyboardVisible = visible;
        updateNavigationVisibility();
        updateEmptyViewport();
    }

    private void updateLegacyKeyboard() {
        // adjustResize exposes the IME as a change of the visible frame on Android 8–10.
        root.getWindowVisibleDisplayFrame(legacyVisibleFrame);
        int width = legacyVisibleFrame.width();
        int height = legacyVisibleFrame.height();
        if (width <= 0 || height <= 0) return;
        if (width != legacyVisibleWidth || !(getCurrentFocus() instanceof EditText)) {
            legacyVisibleWidth = width;
            legacyFullHeight = height;
        } else {
            legacyFullHeight = Math.max(legacyFullHeight, height);
        }
        setKeyboardVisible(getCurrentFocus() instanceof EditText && legacyFullHeight - height >= dp(96));
    }

    private void updateEmptyViewport() {
        if (emptyContent == null || emptyIcon == null) return;
        // Keep actions near the top for filtered searches even before the first IME inset.
        boolean compact = keyboardVisible || (catalogSize > 0 && (!query.isEmpty() || hasCatalogFilters()));
        emptyIcon.setVisibility(compact ? View.GONE : View.VISIBLE);
        emptyContent.setGravity(compact ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER);
        emptyContent.setPadding(dp(24), dp(compact ? 0 : 15), dp(24), dp(compact ? 8 : 25));
    }

    private void updateNavigationVisibility() {
        if (navigation != null) navigation.setVisibility(auxiliaryPage == 0 && !keyboardVisible
                ? View.VISIBLE : View.GONE);
    }

    private void updateTab() {
        if (navigation == null) return;
        cancelDiscoveryCovers();
        shelfScreen.close();
        boolean primary = auxiliaryPage == 0;
        if (!primary || tab != TAB_CATALOG) stopListRatings();
        else scheduleListRatings();
        if (!primary || tab != TAB_DISCOVER) discoveryInput = null;
        mainHeader.setVisibility(primary ? View.VISIBLE : View.GONE);
        updateNavigationVisibility();
        auxiliaryPane.setVisibility(primary ? View.GONE : View.VISIBLE);
        catalogPane.setVisibility(primary && tab == TAB_CATALOG ? View.VISIBLE : View.GONE);
        collectionPane.setVisibility(primary && tab != TAB_CATALOG ? View.VISIBLE : View.GONE);
        updateIndexingLabel();
        if (!primary) {
            renderAuxiliary();
            return;
        }
        topTitle.setText(tab == TAB_SHELF ? text(R.string.main_shelf) : tab == TAB_DISCOVER ? text(R.string.main_discover) : text(R.string.main_catalog));
        sourceLabel.setVisibility(tab == TAB_CATALOG ? View.VISIBLE : View.GONE);
        addSourceButton.setVisibility(tab == TAB_CATALOG ? View.VISIBLE : View.GONE);
        navigation.removeAllViews();
        String[] titles = {text(R.string.main_catalog), text(R.string.main_discover), text(R.string.main_shelf)};
        int[] icons = {R.drawable.ic_nav_catalog, R.drawable.ic_nav_explore, R.drawable.ic_nav_shelf};
        for (int destination : new int[]{TAB_CATALOG, TAB_DISCOVER, TAB_SHELF}) {
            boolean selected = tab == destination;
            LinearLayout target = vertical();
            target.setGravity(Gravity.CENTER);
            target.setMinimumHeight(dp(56));
            target.setPadding(0, dp(4), 0, dp(3));
            ImageView icon = new ImageView(this);
            icon.setImageResource(icons[destination]);
            icon.setColorFilter(selected ? appearance.accent : appearance.muted);
            icon.setPadding(dp(14), dp(3), dp(14), dp(3));
            if (selected) icon.setBackground(round(appearance.soft, 20, 0));
            target.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(30)));
            TextView name = label(titles[destination], 11, selected ? appearance.accent : appearance.muted, true);
            name.setGravity(Gravity.CENTER);
            target.addView(name);
            name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            target.setContentDescription(titles[destination]);
            target.setFocusable(true);
            target.setSelected(selected);
            target.setOnClickListener(view -> {
                if (destination == tab) return;
                cardRequest++;
                dismissKeyboard();
                history.keepTab(TAB_CATALOG);
                restoreDiscoveryScroll = -1;
                tab = destination;
                updateBrowseControls();
                updateTab();
            });
            navigation.addView(target, new LinearLayout.LayoutParams(0, -2, 1));
        }
        if (tab == TAB_SHELF) showShelf();
        if (tab == TAB_DISCOVER) showDiscovery();
        if (tab == TAB_CATALOG && books.isEmpty()) loadPage();
        else if (tab == TAB_CATALOG) scheduleScoreSync();
    }

    private void pickMedia() {
        new AlertDialog.Builder(this).setTitle(text(R.string.main_book_type))
                .setSingleChoiceItems(new String[]{text(R.string.main_books_and_audiobooks), text(R.string.main_text_books), text(R.string.main_audiobooks)},
                        mediaFilter, (dialog, index) -> {
                            mediaFilter = index;
                            dialog.dismiss();
                            updateBrowseControls();
                            resetSearch(false);
                        }).setNegativeButton(text(R.string.main_cancel), null).show();
    }

    private LinearLayout collectionBody() {
        collectionPane.removeAllViews();
        LinearLayout body = vertical();
        body.setPadding(dp(20), dp(4), dp(20), dp(22));
        collectionPane.addView(body);
        return body;
    }

    private void showShelf() {
        shelfScreen.render(collectionBody());
    }

    private void showDiscovery() {
        cancelDiscoveryCovers();
        int request = ++discoveryRequest;
        BookCovers.Discovery previews = BookCovers.get(this).discovery();
        boolean restoreFocus = discoveryInput != null && discoveryInput.hasFocus();
        LinearLayout body = collectionBody();
        List<CatalogSearch.Source> targets = allSearchSources();
        if (targets.isEmpty()) {
            discoveryInput = null;
            boolean loading = restoringLibrary || automaticIndex.active();
            LinearLayout panel = vertical();
            panel.setPadding(dp(18), dp(18), dp(18), dp(18));
            panel.setBackground(round(appearance.card, 20, appearance.surfaceOutline));
            TextView title = label(loading ? text(R.string.main_loading_recommendations) : text(R.string.main_discover_books_from_your_libraries),
                    21, appearance.ink, true);
            if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            panel.addView(title);
            addTop(panel, label(loading ? text(R.string.main_recommendations_will_appear_after_indexing)
                    : text(R.string.main_add_a_source_to_see_genres_top_rated_books),
                    14, appearance.muted, false), 8);
            if (!loading) {
                Button add = button(text(R.string.main_add_a_source), true);
                add.setMinHeight(dp(48));
                add.setOnClickListener(view -> showAddSource());
                addTop(panel, add, 14);
            }
            addTop(body, panel, 4);
            restoreDiscoveryScroll();
            return;
        }
        EditText discoverSearch = searchInput();
        discoveryInput = discoverSearch;
        discoverSearch.setText(discoveryQuery);
        discoverSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { discoveryQuery = text.toString(); }
        });
        ImageButton submit = iconButton(R.drawable.ic_ui_next, text(R.string.main_search_the_catalog), false);
        Runnable find = () -> goCatalog(discoverSearch.getText().toString().trim(), discoveryMedia,
                null, null, discoverSearch.length() == 0);
        submit.setOnClickListener(view -> find.run());
        discoverSearch.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            find.run();
            return true;
        });
        body.addView(searchBar(discoverSearch, submit));
        if (restoreFocus && discoverSearch.requestFocus()) discoverSearch.setSelection(discoverSearch.length());

        LinearLayout modes = horizontal();
        String[] names = {text(R.string.main_all), text(R.string.main_books), text(R.string.main_audio)};
        for (int type = 0; type < names.length; type++) {
            int selection = type;
            Button option = chip(names[type], type == discoveryMedia);
            option.setOnClickListener(view -> {
                if (discoveryMedia == selection) return;
                discoveryMedia = selection;
                showDiscovery();
            });
            appendChip(modes, option);
        }
        addTop(body, modes, 12);
        LinearLayout shelves = vertical();
        addTop(body, shelves, 14);
        TextView loading = label(text(R.string.main_loading_recommendations), 14, appearance.muted, false);
        shelves.addView(loading);
        LinearLayout publicShelves = vertical();
        addTop(body, publicShelves, 14);
        int type = discoveryMedia;
        Set<String> excluded = new LinkedHashSet<>(excludedGenres);
        workers.details.execute(() -> {
            if (request != discoveryRequest) return;
            try {
                List<DiscoveryShelves.Shelf> local = DiscoveryShelves.local(this, targets, type, excluded);
                DiscoveryCatalog.Snapshot fallback = local.isEmpty()
                        ? DiscoveryCatalog.load(targets, type, 9, excluded) : null;
                post(() -> {
                    if (tab != TAB_DISCOVER || auxiliaryPage != 0 || request != discoveryRequest
                            || body.getParent() != collectionPane) return;
                    shelves.removeView(loading);
                    if (fallback != null) drawDiscovery(shelves, fallback);
                    else for (DiscoveryShelves.Shelf shelf : local) addNamedDiscoveryShelf(shelves, shelf, previews);
                    restoreDiscoveryScroll();
                });
            } catch (RuntimeException error) {
                Log.w("KnigoTorrent", "Discovery", error);
                post(() -> {
                    if (request != discoveryRequest || body.getParent() != collectionPane) return;
                    shelves.removeView(loading);
                    addTop(shelves, label(text(R.string.main_could_not_load_recommendations_you_can_still_use_the),
                            14, appearance.muted, false), 8);
                    restoreDiscoveryScroll();
                });
            }
        });
        workers.onlineDiscoveryRequests.execute(() -> {
            if (request != discoveryRequest || Thread.currentThread().isInterrupted()) return;
            try {
                List<DiscoveryShelves.Shelf> lists = DiscoveryShelves.online(this, targets, type, excluded,
                        OpenDiscoveryCollections.load(this));
                post(() -> {
                    if (tab != TAB_DISCOVER || auxiliaryPage != 0 || request != discoveryRequest
                            || body.getParent() != collectionPane) return;
                    if (!lists.isEmpty()) addTop(publicShelves, label(text(R.string.disc_online),
                            24, appearance.ink, true), 6);
                    for (DiscoveryShelves.Shelf shelf : lists) addNamedDiscoveryShelf(publicShelves, shelf, previews);
                });
            } catch (RuntimeException unavailable) {
                Log.w("Booktor", "Public reading lists unavailable", unavailable);
            }
        });
    }

    private void addNamedDiscoveryShelf(LinearLayout body, DiscoveryShelves.Shelf shelf, BookCovers.Discovery previews) {
        String title = text(shelf.title);
        if (!shelf.source.isEmpty()) addTop(body, label(shelf.source, 12, appearance.muted, false), 10);
        addDiscoveryShelf(body, title, shelf.books.subList(0, Math.min(8, shelf.books.size())),
                () -> showNamedDiscoveryShelf(title, shelf.books), previews);
    }

    private void showNamedDiscoveryShelf(String title, List<CatalogSearch.Hit> books) {
        String[] labels = new String[books.size()];
        for (int i = 0; i < labels.length; i++) {
            CatalogSearch.Hit book = books.get(i);
            labels[i] = book.workTitle + (book.book.author.isEmpty() ? "" : "\n" + book.book.author);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setItems(labels, null)
                .setNegativeButton(text(R.string.main_close), null).show();
        discoveryList = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (discoveryList == dialog) discoveryList = null;
        });
        // Keep the collection open under the book card so Back returns to the same list.
        dialog.getListView().setOnItemClickListener((parent, row, position, id) -> chooseDownload(books.get(position)));
    }

    private void drawDiscovery(LinearLayout body, DiscoveryCatalog.Snapshot result) {
        BookCovers.Discovery covers = BookCovers.get(this).discovery();
        if (result.featured != null) {
            body.addView(discoveryFeature(result.featured, covers));
        }
        if (!result.genres.isEmpty()) {
            LinearLayout genres = horizontal();
            for (String genre : result.genres) {
                Button category = chip(FilterLabels.genre(genre), false);
                category.setOnClickListener(view -> goCatalog("", discoveryMedia, genre, CatalogDb.ORDER_DEFAULT, false));
                appendChip(genres, category);
            }
            addTop(body, horizontalStrip(genres), 14);
        }
        addDiscoveryShelf(body, text(R.string.main_top_rated), result.highlyRated, discoveryMedia, CatalogDb.ORDER_RATING, covers);
        addDiscoveryShelf(body, text(R.string.main_audiobooks), result.audio, 2, CatalogDb.ORDER_DEFAULT,
                result.highlyRated.isEmpty() ? covers : null);
        addDiscoveryShelf(body, text(R.string.main_more_from_the_catalog), result.more,
                () -> showNamedDiscoveryShelf(text(R.string.main_more_from_the_catalog), result.more), covers);
        if (result.featured == null && result.more.isEmpty() && result.genres.isEmpty()
                && result.highlyRated.isEmpty() && result.audio.isEmpty()) {
            TextView empty = label(text(R.string.main_try_searching_the_catalog_for_more_books), 14, appearance.muted, false);
            addTop(body, empty, 4);
            Button browse = button(text(R.string.main_open_catalog), true);
            browse.setOnClickListener(v -> goCatalog("", discoveryMedia, null, null, true));
            addTop(body, browse, 10);
        }
    }

    private View discoveryFeature(CatalogSearch.Hit hit, BookCovers.Discovery covers) {
        LinearLayout feature = horizontal();
        feature.setGravity(Gravity.CENTER_VERTICAL);
        feature.setPadding(dp(16), dp(16), dp(16), dp(16));
        feature.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2affffff), appearance.hero(dp(22), dp(1)), null));
        ImageView image = discoveryCover(hit, covers);
        feature.addView(image, new LinearLayout.LayoutParams(dp(94), dp(136)));
        LinearLayout copy = vertical();
        LinearLayout.LayoutParams copyWidth = new LinearLayout.LayoutParams(0, -2, 1);
        copyWidth.leftMargin = dp(16);
        feature.addView(copy, copyWidth);
        if (!hit.book.seriesNumber.isEmpty()) {
            copy.addView(label(text(R.string.main_book_in_series, hit.book.seriesNumber), 11, appearance.heroMuted, true));
        }
        TextView title = label(hit.workTitle, 26, appearance.heroInk, false);
        title.setTypeface(Appearance.serif());
        title.setLetterSpacing(-0.04f);
        title.setMaxLines(3);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        addTop(copy, title, 3);
        if (!hit.book.author.isEmpty()) {
            TextView author = label(hit.book.author, 12, appearance.heroMuted, false);
            author.setMaxLines(2);
            addTop(copy, author, 3);
        }
        if (hit.rating != null && hit.rating.score != null) {
            addTop(copy, label(shortRating(hit.rating), 12, 0xffeeca84, true), 3);
        }
        TextView open = label(text(R.string.main_open), 12, appearance.heroMuted, true);
        addTop(copy, open, 7);
        feature.setContentDescription(hit.workTitle + text(R.string.main_open_book));
        feature.setFocusable(true);
        feature.setOnClickListener(view -> chooseDownload(hit));
        return feature;
    }

    private void addDiscoveryShelf(LinearLayout body, String title, List<CatalogSearch.Hit> entries,
                                   int type, int order, BookCovers.Discovery online) {
        addDiscoveryShelf(body, title, entries, () -> goCatalog("", type, "", order, false), online);
    }

    private void addDiscoveryShelf(LinearLayout body, String title, List<CatalogSearch.Hit> entries,
                                   Runnable showAll, BookCovers.Discovery online) {
        if (entries.isEmpty()) return;
        LinearLayout heading = horizontal();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = label(title, 21, appearance.ink, true);
        name.setLetterSpacing(-0.035f);
        heading.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        Button all = button(text(R.string.main_all_35), false);
        all.setContentDescription(text(R.string.main_all_books) + title);
        all.setOnClickListener(view -> showAll.run());
        heading.addView(all, new LinearLayout.LayoutParams(-2, dp(44)));
        addTop(body, heading, 14);
        LinearLayout tiles = horizontal();
        int index = 0;
        for (CatalogSearch.Hit hit : entries) {
            LinearLayout tile = vertical();
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(appearance.ripple), null,
                    round(Color.WHITE, 11, 0)));
            ImageView cover = discoveryCover(hit, index < 3 ? online : null);
            tile.addView(cover, new LinearLayout.LayoutParams(-1, dp(150)));
            TextView titleView = label(hit.workTitle, 13, appearance.ink, true);
            titleView.setMaxLines(2);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            addTop(tile, titleView, 5);
            if (!hit.book.author.isEmpty()) {
                TextView author = label(hit.book.author, 11, appearance.muted, false);
                author.setSingleLine(true);
                author.setEllipsize(android.text.TextUtils.TruncateAt.END);
                addTop(tile, author, 2);
            }
            if (hit.rating != null && hit.rating.score != null) {
                addTop(tile, label(shortRating(hit.rating), 11, appearance.rating, true), 2);
            }
            String language = hit.book.language.isEmpty() ? "" : FilterLabels.language(hit.book.language);
            if (!language.isEmpty()) addTop(tile, label(language, 11, appearance.accent, true), 2);
            tile.setFocusable(true);
            tile.setContentDescription(hit.workTitle + (hit.book.author.isEmpty() ? "" : ", " + hit.book.author)
                    + (language.isEmpty() ? "" : ", " + language));
            tile.setOnClickListener(view -> chooseDownload(hit));
            LinearLayout.LayoutParams width = new LinearLayout.LayoutParams(dp(105), -2);
            if (index++ > 0) width.leftMargin = dp(12);
            tiles.addView(tile, width);
        }
        addTop(body, horizontalStrip(tiles), 3);
    }

    private ImageView discoveryCover(CatalogSearch.Hit hit, BookCovers.Discovery online) {
        ImageView cover = coverPlaceholder();
        cover.setImageDrawable(new BookJacket(hit.workTitle, hit.book.author));
        BookCovers.Callback loaded = bitmap -> {
            if (bitmap != null) cover.setImageBitmap(bitmap);
        };
        BookCovers.Request request = online == null
                ? BookCovers.get(this).cachedBook(hit.sourceKey, hit.book, loaded)
                : online.load(hit.sourceKey, hit.book, loaded);
        discoveryCovers.add(request);
        return cover;
    }

    private void cancelDiscoveryCovers() {
        for (BookCovers.Request request : discoveryCovers) request.cancel();
        discoveryCovers.clear();
    }

    private static String shortRating(CatalogDb.Rating rating) {
        NumberFormat number = NumberFormat.getNumberInstance(UiLanguage.locale());
        number.setMaximumFractionDigits(2);
        return "★ " + number.format(rating.score) + " / 10";
    }

    private void goCatalog(String text, int media, String genre, Integer order, boolean focus) {
        dismissKeyboard();
        if (discoveryList != null) discoveryList.dismiss();
        if (tab == TAB_DISCOVER) {
            rememberPosition();
            resetDiscoveryFilters();
        }
        auxiliaryPage = 0;
        if (genre != null) {
            filterGenre = genre;
            if (excludedGenres.contains(genre)) {
                excludedGenres = new LinkedHashSet<>(excludedGenres);
                excludedGenres.remove(genre);
            }
        }
        if (order != null) sortOrder = order;
        mediaFilter = media;
        if (text != null) {
            authorFilter = "";
            catalogQuery = "";
            search.setText(text);
        }
        tab = TAB_CATALOG;
        updateBrowseControls();
        resetSearch(false);
        updateTab();
        if (focus && catalogSize > 0) {
            search.requestFocus();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void showMenu(View anchor) {
        showSettings();
    }

    private void showSettings() {
        if (running != null) return;
        dismissKeyboard();
        auxiliaryPage = PAGE_SETTINGS;
        updateTab();
    }

    private void showSources() {
        if (running != null) return;
        dismissKeyboard();
        if (auxiliaryPage != PAGE_SOURCES) sourcesBack = auxiliaryPage;
        auxiliaryPage = PAGE_SOURCES;
        updateTab();
    }

    private void closeAuxiliary() {
        auxiliaryPage = auxiliaryPage == PAGE_SOURCES ? sourcesBack : 0;
        if (auxiliaryPage != PAGE_SOURCES) {
            sourcesScreen = null;
            auxiliaryPane.removeAllViews();
        }
        updateTab();
    }

    private void renderAuxiliary() {
        if (auxiliaryPage == PAGE_SOURCES) {
            if (sourcesScreen == null) {
                auxiliaryPane.removeAllViews();
                sourcesScreen = new SourcesScreen(this, appearance, this::closeAuxiliary, this::showAddSource,
                        this::retryUnavailableSources, this::sourceActions);
                auxiliaryPane.addView(sourcesScreen, new LinearLayout.LayoutParams(-1, -1));
            }
            refreshSourceScreen();
            return;
        }
        sourcesScreen = null;
        auxiliaryPane.removeAllViews();
        LinearLayout header = horizontal();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(6), dp(20), dp(6));
        ImageButton back = iconButton(R.drawable.ic_ui_back, text(R.string.main_back), false);
        back.setOnClickListener(view -> closeAuxiliary());
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView heading = label(text(R.string.main_settings), 25, appearance.ink, false);
        heading.setTypeface(Appearance.serif());
        header.addView(heading);
        auxiliaryPane.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout options = vertical();
        options.setPadding(dp(20), dp(2), dp(20), dp(20));
        scroll.addView(options);
        int count = sourceRegistry.all().size();
        String[] themes = {text(R.string.main_follow_system), text(R.string.main_light), text(R.string.main_dark)};
        addSettingsRow(options, text(R.string.main_book_sources), text(R.string.main_connected) + count, this::showSources);
        addSettingsRow(options, text(R.string.main_interface_language),
                languageLabels()[languageSelection()], this::showLanguagePicker);
        addSettingsRow(options, text(R.string.main_appearance), themes[Appearance.preference(this)], this::showThemePicker);
        addSettingsRow(options, text(R.string.main_color_scheme), Appearance.paletteName(Appearance.palette(this)), this::showPalettePicker);
        addSettingsRow(options, text(R.string.main_online_covers), BookCovers.enabled(this) ? text(R.string.main_on) : text(R.string.main_cached_only),
                this::showCoversSetting);
        BackgroundRatings.Settings ratings = BackgroundRatings.settings(this);
        String ratingConditions = (ratings.wifiOnly ? text(R.string.main_wi_fi_only) : text(R.string.main_any_network))
                + (ratings.requiresCharging ? text(R.string.main_only_while_charging) : text(R.string.main_on_battery_or_charging));
        addSettingsRow(options, text(R.string.ol_settings), text(R.string.ol_settings_detail), this::showOfflineRatingSetting);
        addSettingsRow(options, text(R.string.main_automatic_rating_updates), ratings.enabled ? ratingConditions : text(R.string.main_off),
                this::showBackgroundRatingsSetting);
        addSettingsRow(options, text(R.string.main_convert_a_local_fb2_file), text(R.string.main_epub_or_txt), () -> pick(PICK_FB2));
        auxiliaryPane.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void addSettingsRow(LinearLayout parent, String title, String detail, Runnable action) {
        LinearLayout row = horizontal();
        row.setMinimumHeight(dp(64));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(3), dp(9), dp(3), dp(9));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(appearance.ripple), null,
                round(Color.WHITE, 11, 0)));
        LinearLayout copy = vertical();
        copy.addView(label(title, 15, appearance.ink, true));
        addTop(copy, label(detail, 12, appearance.muted, false), 2);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView arrow = icon(R.drawable.ic_ui_next, appearance.accent);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        row.setFocusable(true);
        row.setContentDescription(title + ", " + detail);
        row.setOnClickListener(view -> {
            if (running == null) action.run();
        });
        parent.addView(row);
        View divider = new View(this);
        divider.setBackgroundColor(appearance.surfaceOutline);
        parent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private void refreshSourceScreen() {
        if (auxiliaryPage == PAGE_SOURCES && sourcesScreen != null) {
            sourcesScreen.update(sourceRegistry.all(), this::sourceStatus, hasUnavailableSources());
        }
    }

    private String sourceStatus(SourceRegistry.Source entry) {
        if (entry.opds()) return text(R.string.main_connected_56);
        IndexedSource indexed = indexedSource(entry.id);
        String status = automaticIndex.status(entry.id);
        String count = indexed == null ? "" : UiCopy.catalogCount(indexed.count);
        if (status == null) return count.isEmpty() ? text(R.string.main_preparing_the_catalog) : count;
        return count.isEmpty() ? status : count + " · " + status;
    }

    private boolean hasUnavailableSources() {
        for (SourceRegistry.Source entry : sourceRegistry.all()) {
            if (!entry.opds() && automaticIndex.status(entry.id) != null && !automaticIndex.processing(entry.id)) return true;
        }
        return false;
    }

    private void retryUnavailableSources() {
        List<SourceRegistry.Source> retry = new ArrayList<>();
        for (SourceRegistry.Source entry : sourceRegistry.all()) {
            if (!entry.opds() && automaticIndex.status(entry.id) != null && !automaticIndex.processing(entry.id)) retry.add(entry);
        }
        automaticIndex.retryAll(retry);
    }

    private void showAddSource() {
        if (running != null || sourcePicker != null) return;
        Dialog sheet = new Dialog(this, appearance.theme);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        sheet.setCanceledOnTouchOutside(true);
        LinearLayout panel = vertical();
        GradientDrawable shape = round(appearance.card, 0, appearance.surfaceOutline);
        float radius = dp(25);
        shape.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        panel.setPadding(dp(20), dp(9), dp(20), dp(14));
        panel.setBackground(shape);
        View grip = new View(this);
        grip.setBackground(round(appearance.outline, 4, 0));
        LinearLayout.LayoutParams gripSize = new LinearLayout.LayoutParams(dp(31), dp(4));
        gripSize.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(grip, gripSize);
        LinearLayout heading = horizontal();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label(text(R.string.main_add_a_source), 24, appearance.ink, false);
        title.setTypeface(Appearance.serif());
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = iconButton(R.drawable.ic_ui_close, text(R.string.main_close), true);
        close.setOnClickListener(view -> sheet.dismiss());
        heading.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        addTop(panel, heading, 8);

        addSettingsRow(panel, text(R.string.main_zip_torrent_file_or_magnet_list), text(R.string.main_archive_hint), () -> {
            sheet.dismiss();
            pick(PICK_TORRENT);
        });
        addSettingsRow(panel, text(R.string.main_magnet_link), text(R.string.main_paste_link), () -> {
            sheet.dismiss();
            askMagnet();
        });
        addSettingsRow(panel, text(R.string.main_opds_catalog), text(R.string.main_enter_address), () -> {
            sheet.dismiss();
            showOpdsForm();
        });
        Window window = sheet.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.6f);
        window.setGravity(Gravity.BOTTOM);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            panel.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bounds = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(dp(20) + bounds.left, dp(9), dp(20) + bounds.right, dp(14) + bounds.bottom);
                return insets;
            });
        }
        sheet.setContentView(panel);
        sourcePicker = sheet;
        sheet.setOnDismissListener(dialog -> {
            if (sourcePicker == sheet) sourcePicker = null;
        });
        sheet.show();
        window.setLayout(-1, -2);
    }

    private void showCoversSetting() {
        LinearLayout options = vertical();
        options.setPadding(dp(22), dp(10), dp(22), dp(6));
        CheckBox online = new CheckBox(this);
        online.setText(R.string.main_load_on_discover_and_in_book_details);
        online.setChecked(BookCovers.enabled(this));
        online.setMinHeight(dp(48));
        options.addView(online);
        CheckBox pieces = new CheckBox(this);
        pieces.setText(R.string.main_cover_pieces);
        pieces.setChecked(BookCovers.pieceDownloads(this));
        pieces.setEnabled(online.isChecked());
        pieces.setMinHeight(dp(48));
        addTop(options, pieces, 10);
        online.setOnCheckedChangeListener((button, checked) -> pieces.setEnabled(checked));
        addTop(options, label(text(R.string.main_cover_pieces_detail), 13, appearance.muted, false), 8);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(options);
        new AlertDialog.Builder(this).setTitle(R.string.main_online_covers)
                .setView(scroll).setNegativeButton(R.string.main_cancel, null)
                .setPositiveButton(R.string.main_save, (dialog, choice) -> {
                    BookCovers.setEnabled(this, online.isChecked());
                    BookCovers.setPieceDownloads(this, pieces.isChecked());
                    if (auxiliaryPage == PAGE_SETTINGS) renderAuxiliary();
                }).show();
    }

    private void showOfflineRatingSetting() {
        OpenLibraryRatings.Snapshot installed = OpenLibraryRatings.get(this).current();
        String state = installed == null ? text(R.string.ol_no_pack)
                : text(R.string.ol_installed, installed.date, number(installed.works));
        LinearLayout options = vertical();
        options.setPadding(dp(22), dp(10), dp(22), dp(6));
        options.addView(label(text(R.string.ol_download_description), 14, appearance.ink, false));
        addTop(options, label(state, 13, appearance.muted, false), 10);
        Switch inList = new Switch(this);
        inList.setText(R.string.main_online_list_ratings);
        inList.setMinHeight(dp(54));
        inList.setChecked(preferences.getBoolean(LIST_RATINGS, true));
        inList.setOnCheckedChangeListener((button, enabled) ->
                preferences.edit().putBoolean(LIST_RATINGS, enabled).apply());
        addTop(options, inList, 10);
        Switch auto = new Switch(this);
        auto.setText(R.string.ol_auto_wifi);
        auto.setMinHeight(dp(54));
        auto.setChecked(RatingsPackJobService.enabled(this));
        auto.setOnCheckedChangeListener((button, enabled) -> RatingsPackJobService.setEnabled(this, enabled));
        addTop(options, auto, 10);
        new AlertDialog.Builder(this).setTitle(R.string.ol_settings)
                .setView(options)
                .setNegativeButton(text(R.string.main_close), null)
                .setNeutralButton(R.string.ol_import, (dialog, which) -> pick(PICK_RATING_PACK))
                .setPositiveButton(R.string.ol_download, (dialog, which) -> downloadRatingPack())
                .show();
    }

    private void downloadRatingPack() {
        if (running != null) return;
        if (auxiliaryPage != 0) closeAuxiliary();
        run(text(R.string.ol_checking_update), task -> {
            try {
                RatingsPackDownload.Result result = RatingsPackDownload.update(this, java.net.URL::openConnection,
                        () -> !task.cancelled, bytes -> task.transfer(text(R.string.ol_downloading_pack,
                                java.text.NumberFormat.getNumberInstance(UiLanguage.locale())
                                        .format(bytes / (1024.0 * 1024.0)))),
                        count -> task.transfer(text(R.string.ol_import_progress, number(count))));
                RatingsPackJobService.markChecked(this);
                task.success(result.downloaded
                        ? text(R.string.ol_done, result.snapshot.date, number(result.matched))
                        : text(R.string.ol_pack_up_to_date, result.snapshot.date), this::scheduleOfflineRatings);
            } catch (IOException unavailable) {
                if (task.cancelled || Thread.currentThread().isInterrupted()) {
                    throw new java.io.InterruptedIOException();
                }
                throw new IOException(text(R.string.ol_download_failed));
            }
        });
        if (running != null) running.importingRatings = true;
    }

    private void importRatingPack(Uri uri) {
        if (running != null) return;
        if (auxiliaryPage != 0) closeAuxiliary();
        List<CatalogSearch.Source> sources = allSearchSources();
        run(text(R.string.ol_importing), task -> {
            OpenLibraryRatings index = OpenLibraryRatings.get(this);
            OpenLibraryRatings.Snapshot installed;
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                installed = index.install(input, count ->
                        task.transfer(text(R.string.ol_import_progress, number(count))));
            }
            long matched = 0;
            try {
                for (CatalogSearch.Source source : sources) {
                    TorrentRanges.checkInterrupted();
                    OpenLibraryRatings.Projection projection = index.applyTo(source.database, source.sourceKey,
                            () -> !task.cancelled, count ->
                                    task.transfer(text(R.string.ol_matching, number(count))));
                    matched += projection.matched;
                }
            } finally {
                refreshRatingList();
            }
            task.success(text(R.string.ol_done, installed.date, number(matched)), this::scheduleOfflineRatings);
        });
        if (running != null) running.importingRatings = true;
    }

    private void showBackgroundRatingsSetting() {
        BackgroundRatings.Settings current = BackgroundRatings.settings(this);
        LinearLayout options = vertical();
        options.setPadding(dp(22), dp(6), dp(22), dp(8));
        Switch enabled = new Switch(this);
        enabled.setText(text(R.string.main_update_in_the_background));
        enabled.setChecked(current.enabled);
        enabled.setMinHeight(dp(48));
        options.addView(enabled, new LinearLayout.LayoutParams(-1, -2));
        TextView coverage = label("", 14, appearance.ink, true);
        addTop(options, coverage, 10);
        addTop(options, label(text(R.string.main_ratings_background_detail), 13, appearance.muted, false), 8);

        addTop(options, label(text(R.string.main_network), 13, appearance.muted, true), 12);
        RadioGroup networks = new RadioGroup(this);
        RadioButton any = new RadioButton(this);
        any.setId(View.generateViewId());
        any.setText(text(R.string.main_any_network));
        any.setMinHeight(dp(48));
        networks.addView(any);
        RadioButton wifi = new RadioButton(this);
        wifi.setId(View.generateViewId());
        wifi.setText(text(R.string.main_wi_fi_only));
        wifi.setMinHeight(dp(48));
        networks.addView(wifi);
        networks.check(current.wifiOnly ? wifi.getId() : any.getId());
        options.addView(networks);

        CheckBox charging = new CheckBox(this);
        charging.setText(text(R.string.main_only_while_charging_70));
        charging.setChecked(current.requiresCharging);
        charging.setMinHeight(dp(48));
        addTop(options, charging, 8);

        Runnable syncControls = () -> {
            boolean available = enabled.isChecked();
            any.setEnabled(available);
            wifi.setEnabled(available);
            charging.setEnabled(available);
        };
        enabled.setOnCheckedChangeListener((view, checked) -> syncControls.run());
        syncControls.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(options);
        new AlertDialog.Builder(this)
                .setTitle(text(R.string.main_automatic_rating_updates))
                .setView(scroll)
                .setNegativeButton(text(R.string.main_cancel), null)
                .setPositiveButton(text(R.string.main_save), (dialog, which) -> {
                    BackgroundRatings.configure(this, enabled.isChecked(), wifi.isChecked(), charging.isChecked());
                    if (auxiliaryPage == PAGE_SETTINGS) renderAuxiliary();
                }).show();
        coverage.post(() -> updateRatingCoverage(coverage));
    }

    private void updateRatingCoverage(TextView label) {
        if (isDestroyed() || !label.isAttachedToWindow()) return;
        List<CatalogSearch.Source> sources = allSearchSources();
        workers.details.execute(() -> {
            long rated = 0, total = 0, russian = 0;
            for (CatalogSearch.Source source : sources) {
                rated += source.database.ratedCount(source.sourceKey);
                russian += source.database.ratedRussianCount(source.sourceKey);
                total += source.database.count(source.sourceKey);
            }
            String counts = text(R.string.main_ratings_coverage, number(rated), number(total), number(russian));
            long importing = RatingsPackJobService.importing;
            post(() -> {
                if (!label.isAttachedToWindow()) return;
                label.setText(importing == 0 ? counts : counts + "\n" + text(R.string.ol_import_progress, number(importing)));
                label.postDelayed(() -> updateRatingCoverage(label), 5000);
            });
        });
    }

    private IndexedSource indexedSource(String id) {
        for (IndexedSource entry : indexedSources) {
            if (entry.source.id.equals(id)) return entry;
        }
        return null;
    }

    private void chooseSearchScope() {
        List<IndexedSource> ready = indexedSources;
        List<String> labels = new ArrayList<>();
        labels.add(text(R.string.main_all_libraries));
        int checked = 0;
        for (IndexedSource entry : ready) {
            labels.add(entry.source.name);
            if (entry.source.id.equals(scopeId)) checked = labels.size() - 1;
        }
        new AlertDialog.Builder(this).setTitle(text(R.string.main_search_in))
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dialog, index) -> {
                    dialog.dismiss();
                    selectScope(index == 0 ? null : ready.get(index - 1).source.id);
                }).setNeutralButton(text(R.string.main_sources), (dialog, index) -> showSources())
                .setNegativeButton(text(R.string.main_close), null).show();
    }

    private void selectScope(String id) {
        scopeId = id;
        setIndexedSources(indexedSources);
    }

    private void sourceActions(SourceRegistry.Source target) {
        if (target.opds()) {
            new AlertDialog.Builder(this).setTitle(target.name)
                    .setItems(new String[]{text(R.string.main_open_catalog), text(R.string.main_remove_source)}, (dialog, index) -> {
                        if (index == 0) openOpds(target);
                        else disconnect(target);
                    }).setNegativeButton(text(R.string.main_back), (dialog, index) -> showSources()).show();
            return;
        }
        List<String> actions = new ArrayList<>();
        List<Runnable> callbacks = new ArrayList<>();
        boolean processing = automaticIndex.processing(target.id);
        if (indexedSource(target.id) != null) {
            actions.add(text(R.string.main_show_books_from_this_source));
            callbacks.add(() -> {
                auxiliaryPage = 0;
                tab = TAB_CATALOG;
                selectScope(target.id);
                updateTab();
            });
        } else if (!processing) {
            actions.add(text(R.string.main_start_automatic_indexing));
            callbacks.add(() -> {
                if (!automaticIndex.processing(target.id) && indexedSource(target.id) == null) automaticIndex.retry(target);
            });
        }
        actions.add(text(R.string.main_add_a_torrent_or_zip_file_to_this_source));
        callbacks.add(() -> {
            nextPartSource = target.id;
            pick(PICK_SOURCE_PART);
        });
        if (!target.magnets.isEmpty()) {
            actions.add(text(R.string.main_add_magnet_links) + target.magnets.size());
            callbacks.add(() -> showMagnets(target));
        }
        if (!target.parts.isEmpty()) {
            actions.add(text(R.string.main_import_inpx_from_this_device));
            callbacks.add(() -> openTorrentLibrary(target, () -> pick(PICK_INDEX)));
            actions.add(text(R.string.main_choose_an_index_from_the_torrent));
            callbacks.add(() -> openTorrentLibrary(target, () -> chooseLibraryIndex(library)));
        }
        actions.add(text(R.string.main_remove_source));
        callbacks.add(() -> disconnect(target));
        new AlertDialog.Builder(this).setTitle(processing ? target.name + " · " + text(R.string.main_index_active) : target.name)
                .setItems(actions.toArray(new String[0]), (dialog, index) -> callbacks.get(index).run())
                .setNegativeButton(text(R.string.main_back), (dialog, index) -> showSources()).show();
    }

    private void disconnect(SourceRegistry.Source target) {
        new AlertDialog.Builder(this).setTitle(text(R.string.main_remove_source_85))
                .setMessage(text(R.string.main_remove_source_message, target.name))
                .setNegativeButton(text(R.string.main_cancel), null)
                .setPositiveButton(text(R.string.main_remove), (dialog, index) -> run(text(R.string.main_removing_source), task -> {
                    sourceRegistry.disconnect(target.id);
                    automaticIndex.cancel(target.id);
                    if (target.id.equals(preferences.getString("active-source-v2", null))
                            || (library != null && target.id.equals(library.source.id))) {
                        preferences.edit().remove("active-source-v2").remove("source").apply();
                    }
                    post(() -> {
                        if (library != null && target.id.equals(library.source.id)) library = null;
                        if (target.id.equals(scopeId)) scopeId = null;
                        refreshCatalogues();
                    });
                    task.success(text(R.string.main_source_removed), this::showSources);
                })).show();
    }

    private static final String[] UI_LANGUAGES = {
            UiLanguage.SYSTEM, UiLanguage.ENGLISH, UiLanguage.RUSSIAN
    };

    private String[] languageLabels() {
        return new String[]{text(R.string.main_follow_system), text(R.string.main_language_english),
                text(R.string.main_language_russian)};
    }

    private int languageSelection() {
        String current = UiLanguage.preference(this);
        for (int i = 0; i < UI_LANGUAGES.length; i++) {
            if (UI_LANGUAGES[i].equals(current)) return i;
        }
        return 0;
    }

    private void showLanguagePicker() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.main_interface_language)
                .setSingleChoiceItems(languageLabels(), languageSelection(), (dialog, choice) -> {
                    dialog.dismiss();
                    if (choice == languageSelection()) return;
                    UiLanguage.setPreference(this, UI_LANGUAGES[choice]);
                    recreate();
                })
                .setNegativeButton(text(R.string.main_cancel), null).show();
    }

    private void showThemePicker() {
        int current = Appearance.preference(this);
        new AlertDialog.Builder(this)
                .setTitle(text(R.string.main_appearance))
                .setSingleChoiceItems(new String[]{text(R.string.main_follow_system), text(R.string.main_light_90), text(R.string.main_dark_91)}, current, (dialog, choice) -> {
                    Appearance.setPreference(this, choice);
                    dialog.dismiss();
                    if (appearance.dark != Appearance.resolve(this).dark) recreate();
                }).setNegativeButton(text(R.string.main_cancel), null).show();
    }

    private void showPalettePicker() {
        int current = Appearance.palette(this);
        String[] palettes = new String[Appearance.PALETTE_COUNT];
        for (int i = 0; i < palettes.length; i++) palettes[i] = Appearance.paletteName(i);
        new AlertDialog.Builder(this).setTitle(text(R.string.main_color_scheme))
                .setSingleChoiceItems(palettes, current, (dialog, choice) -> {
                    Appearance.setPalette(this, choice);
                    dialog.dismiss();
                    if (current != choice) recreate();
                }).setNegativeButton(text(R.string.main_cancel), null).show();
    }

    private EditText field(LinearLayout body, String hint, int inputType) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setInputType(inputType);
        addTop(body, input, 6);
        return input;
    }

    private void showOpdsForm() {
        LinearLayout form = vertical();
        form.setPadding(dp(22), dp(8), dp(22), dp(7));
        EditText title = field(form, text(R.string.main_name_optional), InputType.TYPE_CLASS_TEXT);
        EditText address = field(form, "https://…/opds", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field(form, text(R.string.main_username_optional), InputType.TYPE_CLASS_TEXT);
        EditText password = field(form, text(R.string.main_password_optional),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(text(R.string.main_add_opds_catalog)).setView(form)
                .setNegativeButton(text(R.string.main_cancel), null).setPositiveButton(text(R.string.main_add), null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                SourceRegistry.Source entry = sourceRegistry.addOpds(title.getText().toString(),
                        address.getText().toString(), user.getText().toString(), password.getText().toString());
                dialog.dismiss();
                openOpds(entry);
            } catch (IOException invalid) {
                address.setError(invalid.getMessage());
            }
        });
    }

    private void openOpds(SourceRegistry.Source entry) {
        Intent intent = new Intent(this, OpdsActivity.class).putExtra(OpdsActivity.EXTRA_SOURCE_ID, entry.id);
        startActivity(intent);
    }

    private void askMagnet() {
        LinearLayout form = vertical();
        form.setPadding(dp(22), dp(7), dp(22), dp(7));
        EditText input = field(form, "magnet:?xt=…", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextView error = label(text(R.string.main_paste_a_single_magnet_link), 14, appearance.error, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        addTop(form, error, 4);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { error.setVisibility(View.GONE); }
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(text(R.string.main_add_magnet_link)).setView(form)
                .setNegativeButton(text(R.string.main_cancel), null).setPositiveButton(text(R.string.main_connect), null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            List<TorrentCollectionImport.Source> links = TorrentCollectionImport.parseMagnets(
                    input.getText().toString(), "", "");
            if (links.size() != 1) {
                error.setVisibility(View.VISIBLE);
                input.requestFocus();
                return;
            }
            dialog.dismiss();
            runIndexIntake(text(R.string.main_adding_source), task -> {
                List<SourceRegistry.Source> added = sourceRegistry.addBundle(links, null);
                automaticIndex.enqueue(added);
                task.success(text(R.string.main_source_added), () -> selectScope(null));
            });
        });
    }

    private void showMagnets(SourceRegistry.Source target) {
        if (target.magnets.isEmpty()) return;
        String[] labels = new String[target.magnets.size()];
        for (int i = 0; i < labels.length; i++) {
            List<TorrentCollectionImport.Source> parsed = TorrentCollectionImport.parseMagnets(target.magnets.get(i), "", "");
            labels[i] = parsed.isEmpty() ? text(R.string.main_torrent) + (i + 1) : parsed.get(0).title;
        }
        new AlertDialog.Builder(this).setTitle(text(R.string.main_additional_magnet_links)).setItems(labels, (dialog, choice) ->
                resolveMagnet(target, target.magnets.get(choice), labels[choice]))
                .setNegativeButton(text(R.string.main_cancel), null).show();
    }

    private void resolveMagnet(SourceRegistry.Source target, String magnet, String title) {
        runIndexIntake(text(R.string.main_fetching_the_file_list_from_peers), task -> {
            File staging = transfers.newOperationDirectory();
            try {
                File result = new File(staging, "magnet.torrent");
                MagnetMetadata.resolve(magnet, result);
                List<TorrentCollectionImport.Source> found = TorrentCollectionImport.discover(result,
                        title + ".torrent", torrentFolder());
                if (found.isEmpty() || found.get(0).meta == null) {
                    throw new IOException(text(R.string.main_could_not_read_the_torrent_metadata));
                }
                SourceRegistry.Source connected = sourceRegistry.addResolved(target, magnet, found.get(0).reference);
                automaticIndex.retry(connected);
                task.success(text(R.string.main_torrent_file_list_received), null);
            } finally {
                BookTransfers.deleteTree(staging);
            }
        });
    }

    private void updateIndexingLabel() {
        if (indexingLabel == null) return;
        refreshSourceScreen();
        int all = 0;
        int waiting = 0;
        List<String> stages = new ArrayList<>();
        boolean compact = catalogSize > 0 || getResources().getConfiguration().screenHeightDp < 540;
        for (SourceRegistry.Source entry : sourceRegistry.all()) {
            if (entry.opds()) continue;
            all++;
            String stage = automaticIndex.status(entry.id);
            if (stage == null) continue;
            if (!automaticIndex.processing(entry.id)) waiting++;
            else if (stages.size() < (compact ? 1 : 2)) stages.add(entry.name + " · " + stage);
        }
        boolean active = automaticIndex.active();
        String text = active ? text(R.string.main_updating_libraries, indexedSources.size(), all)
                : waiting > 0 ? text(R.string.main_sources_with_errors) + waiting : "";
        if (active && !stages.isEmpty()) text += "\n" + String.join("\n", stages);
        indexingLabel.setMaxLines(compact ? 3 : 8);
        indexingLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        indexingLabel.setText(text);
        indexingLabel.setVisibility(text.isEmpty() || tab != TAB_CATALOG || auxiliaryPage != 0 ? View.GONE : View.VISIBLE);
    }

    private void updateBrowseControls() {
        boolean ready = catalogSize > 0;
        boolean authorPage = ready && !authorFilter.isEmpty();
        IndexedSource scoped = indexedSource(scopeId);
        sourceLabel.setText(authorPage ? text(R.string.main_books_by) + authorFilter
                : !ready ? text(R.string.main_books_from_your_sources)
                : (scoped == null ? "" : scoped.source.name + " · ") + UiCopy.catalogCount(catalogSize));
        backToCatalog.setVisibility(authorPage || (ready && history.hasParent()) ? View.VISIBLE : View.GONE);
        if (history.hasParent()) {
            backToCatalog.setText(text(R.string.main_back));
            backToCatalog.setContentDescription(text(R.string.main_back));
        } else {
            backToCatalog.setText(text(R.string.main_catalog_4));
            backToCatalog.setContentDescription(text(R.string.main_back_to_catalog));
        }
        catalogSearchBar.setVisibility(ready ? View.VISIBLE : View.GONE);
        search.setHint(authorPage ? text(R.string.main_search_this_author_s_books) : text(R.string.main_title_author_or_series));
        filterStrip.setVisibility(ready ? View.VISIBLE : View.GONE);
        String library = scoped == null ? "" : scoped.source.name.split(" · ", 2)[0].trim();
        currentSource.setText(scoped == null ? text(R.string.main_sources)
                : library.isEmpty() || library.length() > 12 ? text(R.string.main_1_source) : library);
        currentSource.setTextColor(scoped == null ? appearance.muted : appearance.accent);
        currentSource.setContentDescription(scoped == null ? text(R.string.main_choose_sources_all_libraries_selected)
                : text(R.string.main_choose_sources_selected) + scoped.source.name);
        mediaButton.setText(mediaFilter == 1 ? text(R.string.main_books) : mediaFilter == 2 ? text(R.string.main_audio) : text(R.string.main_format));
        mediaButton.setContentDescription(text(R.string.main_format_115) + (mediaFilter == 1 ? text(R.string.main_text_books_116)
                : mediaFilter == 2 ? text(R.string.main_audiobooks_117) : text(R.string.main_books_and_audiobooks_118)));
        randomButton.setEnabled(running == null);
        boolean ratingSort = ready && sortOrder == CatalogDb.ORDER_RATING;
        ratingActions.setVisibility(ratingSort ? View.VISIBLE : View.GONE);
        reorderRatings.setEnabled(running == null);
        ratingsButton.setEnabled(running == null);
        String applied = BrowseFiltersDialog.summary(filterLanguage, filterGenre, excludedGenres, sortOrder);
        filtersButton.setText(applied.isEmpty() ? text(R.string.main_filters) : text(R.string.main_filters_119));
        filtersButton.setContentDescription(applied.isEmpty() ? text(R.string.main_filters_and_sorting)
                : text(R.string.main_filters_and_sorting_active) + applied);
        activeFilters.setText(applied.isEmpty() ? "" : text(R.string.main_active) + applied);
        activeFilters.setVisibility(ready && !applied.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void addBrowseButton(Button button) {
        button.setMinimumHeight(dp(48));
        button.setMinHeight(dp(48));
        button.setPadding(dp(8), dp(4), dp(8), dp(4));
        button.setSingleLine(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2, 1);
        if (browseActions.getChildCount() != 0) params.setMarginStart(dp(6));
        browseActions.addView(button, params);
    }

    private void applyBrowseFilters(String language, String genre, Set<String> excluded, int order) {
        filterLanguage = language;
        filterGenre = genre;
        excludedGenres = new LinkedHashSet<>(excluded);
        sortOrder = order;
        preferences.edit().putString("filter-language", language).putString("filter-genre", genre)
                .putStringSet("filter-genre-excluded", new LinkedHashSet<>(excludedGenres))
                .putInt("sort-order", order).apply();
        updateBrowseControls();
        resetSearch(false);
    }

    void showGenre(String code) {
        if (tab != TAB_DISCOVER) rememberPosition();
        goCatalog("", 0, code, CatalogDb.ORDER_DEFAULT, false);
    }

    private void resetDiscoveryFilters() {
        // Discover spans all sources. Hidden Catalog filters must not hide the selected item.
        scopeId = null;
        filterGenre = "";
        filterLanguage = "";
        sortOrder = CatalogDb.ORDER_DEFAULT;
        mediaFilter = discoveryMedia;
        countActiveCatalogues();
    }

    private void showAuthor(String author) {
        if (tab == TAB_CATALOG && (catalogSize == 0 || (author.equals(authorFilter) && query.isEmpty()))) return;
        if (discoveryList != null) discoveryList.dismiss();
        rememberPosition();
        if (tab == TAB_DISCOVER) resetDiscoveryFilters();
        tab = TAB_CATALOG;
        auxiliaryPage = 0;
        if (authorFilter.isEmpty()) catalogQuery = query;
        authorFilter = author;
        updateBrowseControls();
        search.setText("");
        resetSearch(false);
        updateTab();
        dismissKeyboard();
    }

    private void leaveAuthor() {
        dismissKeyboard();
        Bundle parent = history.back();
        if (parent == null) {
            authorFilter = "";
            updateBrowseControls();
            search.setText(catalogQuery);
            resetSearch(false);
            return;
        }
        tab = parent.getInt("tab");
        authorFilter = parent.getString("author", "");
        catalogQuery = parent.getString("catalogQuery", "");
        scopeId = parent.getString("scope");
        filterLanguage = parent.getString("language", "");
        filterGenre = parent.getString("genre", "");
        ArrayList<String> excluded = parent.getStringArrayList("excluded");
        excludedGenres = excluded == null ? Collections.emptySet() : new LinkedHashSet<>(excluded);
        sortOrder = parent.getInt("sort");
        mediaFilter = parent.getInt("media");
        countActiveCatalogues();
        updateBrowseControls();
        search.setText(parent.getString("query", ""));
        resetSearch(false);
        if (tab == TAB_CATALOG) {
            restoreCatalogFirst = parent.getInt("first");
            restoreCatalogTop = parent.getInt("top");
        } else if (tab == TAB_DISCOVER) {
            restoreDiscoveryScroll = parent.getInt("scroll");
        }
        updateTab();
        if (tab == TAB_SHELF) {
            int scroll = parent.getInt("scroll");
            collectionPane.post(() -> collectionPane.scrollTo(0, scroll));
        }
    }

    private void restoreDiscoveryScroll() {
        if (restoreDiscoveryScroll < 0) return;
        int scroll = restoreDiscoveryScroll;
        restoreDiscoveryScroll = -1;
        collectionPane.post(() -> {
            if (tab == TAB_DISCOVER) collectionPane.scrollTo(0, scroll);
        });
    }

    private void rememberPosition() {
        history.push(tab, catalogQuery, scopeId, searchCriteria(sortOrder),
                firstVisibleBook(), firstBookOffset(), collectionPane.getScrollY());
    }

    private int firstVisibleBook() {
        return restoreCatalogFirst >= 0 ? restoreCatalogFirst : list.getFirstVisiblePosition();
    }

    private int firstBookOffset() {
        if (restoreCatalogFirst >= 0) return restoreCatalogTop;
        View first = list.getChildAt(0);
        return first == null ? 0 : first.getTop() - list.getPaddingTop();
    }

    private void dismissKeyboard() {
        View focused = getCurrentFocus();
        View target = focused != null ? focused : root;
        if (target != null && target.getWindowToken() != null) {
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(target.getWindowToken(), 0);
        }
        if (focused instanceof EditText) focused.clearFocus();
    }

    private void showFilters() {
        if (catalogSize == 0) return;
        dismissKeyboard();
        List<CatalogSearch.Source> targets = searchSources();
        filtersButton.setEnabled(false);
        workers.searches.execute(() -> {
            try {
                Set<String> languages = new LinkedHashSet<>();
                Set<String> genres = new LinkedHashSet<>();
                for (CatalogSearch.Source target : targets) {
                    languages.addAll(target.database.languages(target.sourceKey));
                    genres.addAll(target.database.genres(target.sourceKey));
                }
                post(() -> {
                    filtersButton.setEnabled(true);
                    if (catalogSize == 0) return;
                    new BrowseFiltersDialog(this, appearance, new ArrayList<>(languages), new ArrayList<>(genres),
                            filterLanguage, filterGenre,
                            excludedGenres, sortOrder, this::applyBrowseFilters).show();
                });
            } catch (RuntimeException error) {
                post(() -> {
                    filtersButton.setEnabled(true);
                    if (running == null) showStatus(text(R.string.main_could_not_load_catalog_filters), true, null);
                });
            }
        });
    }

    private void findRandom() {
        if (running != null || catalogSize == 0) return;
        dismissKeyboard();
        List<CatalogSearch.Source> targets = searchSources();
        CatalogSearch.Query criteria = searchCriteria(CatalogDb.ORDER_RANDOM);
        int generation = pager.generation();
        randomButton.setEnabled(false);
        workers.details.execute(() -> {
            try {
                CatalogSearch.Hit hit = CatalogSearch.random(targets, criteria);
                post(() -> {
                    randomButton.setEnabled(running == null);
                    if (generation != pager.generation() || running != null || tab != TAB_CATALOG || auxiliaryPage != 0) return;
                    if (hit == null) showStatus(text(R.string.main_no_books_match_the_selected_filters), false, null);
                    else chooseDownload(hit);
                });
            } catch (RuntimeException error) {
                post(() -> {
                    randomButton.setEnabled(running == null);
                    if (running == null) showStatus(text(R.string.main_could_not_pick_a_book), true, null);
                });
            }
        });
    }

    private void resetSearchPreservingPosition() {
        int first = firstVisibleBook();
        int top = firstBookOffset();
        resetSearch(false, true);
        restoreCatalogFirst = first;
        restoreCatalogTop = top;
    }

    private BookCovers.Discovery catalogPreviews;

    private void resetSearch(boolean delay) {
        resetSearch(delay, false);
    }

    private void resetSearch(boolean delay, boolean preserveRatings) {
        if (!preserveRatings) stopListRatings();
        cardRequest++;
        catalogPreviews = query.isEmpty() ? BookCovers.get(this).catalogPreviews() : BookCovers.get(this).searchPreviews();
        restoreCatalogFirst = -1;
        main.removeCallbacks(searchDebounce);
        pager.reset(catalogSize > 0);
        books.clear();
        bookHits.clear();
        adapter.notifyDataSetChanged();
        showResults();
        if (delay) main.postDelayed(searchDebounce, 220);
        else loadPage();
    }

    private CatalogSearch.Query searchCriteria(int order) {
        return new CatalogSearch.Query(query, authorFilter, filterLanguage, filterGenre, excludedGenres, order, mediaFilter);
    }

    private void loadPage() {
        loadPage(false);
    }

    private void loadPage(boolean reorder) {
        if (tab != TAB_CATALOG || auxiliaryPage != 0 || isDestroyed()) return;
        pager.next(() -> {
            CatalogSearch.Query criteria = searchCriteria(sortOrder);
            IndexedSource scoped = indexedSource(scopeId);
            BackgroundRatings.prioritize(this, criteria, scoped == null ? null : scoped.searchable.sourceKey);
            return new CatalogSearch.Pages(searchSources(), criteria, bookDetails::isbn);
        }, result -> {
            if (reorder) {
                books.clear();
                bookHits.clear();
            }
            for (CatalogSearch.Hit hit : result) {
                books.add(hit.book);
                bookHits.put(hit.book, hit);
            }
            adapter.notifyDataSetChanged();
            showResults();
            if (reorder) list.setSelection(0);
            if (restoreCatalogFirst >= 0) {
                if (books.size() <= restoreCatalogFirst && pager.hasMore()) {
                    loadPage();
                } else {
                    int first = Math.min(restoreCatalogFirst, books.size() - 1);
                    if (first >= 0) list.setSelectionFromTop(first, restoreCatalogTop);
                    restoreCatalogFirst = -1;
                }
            }
            scheduleListRatings();
        }, error -> {
            Log.e("KnigoTorrent", "Catalog search", error);
            showResults();
            if (running == null) showStatus(text(R.string.main_could_not_read_the_catalog), true, null);
        });
    }

    private void emptyAction(Button button, String text, Runnable action) {
        button.setVisibility(action == null ? View.GONE : View.VISIBLE);
        button.setOnClickListener(action == null ? null : view -> action.run());
        button.setText(text);
    }

    private boolean hasCatalogFilters() {
        return mediaFilter != 0 || !filterLanguage.isEmpty() || !filterGenre.isEmpty()
                || !excludedGenres.isEmpty() || sortOrder != CatalogDb.ORDER_DEFAULT;
    }

    private void showResults() {
        updateEmptyViewport();
        boolean empty = books.isEmpty();
        list.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyPanel.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (!empty) return;
        emptyAction(emptyPrimary, "", null);
        emptyAction(emptySecondary, "", null);
        if (restoringLibrary || pager.hasMore()) {
            emptyTitle.setText(restoringLibrary ? text(R.string.main_opening_the_catalog) : text(R.string.main_searching_for_books));
            emptyDetail.setText("");
        } else if (catalogSize == 0) {
            boolean scanning = automaticIndex.active();
            emptyTitle.setText(scanning ? text(R.string.main_preparing_the_catalog_129) : text(R.string.main_add_your_first_library));
            emptyDetail.setText(scanning ? text(R.string.main_books_will_appear_here_when_indexing_is_complete)
                    : text(R.string.main_add_a_zip_file_torrent_file_magnet_link_or));
            if (!scanning) emptyAction(emptyPrimary, text(R.string.main_add_a_source), this::showAddSource);
            if (!sourceRegistry.all().isEmpty()) emptyAction(emptySecondary, text(R.string.main_manage_sources), this::showSources);
        } else {
            boolean filtered = hasCatalogFilters();
            emptyTitle.setText(text(R.string.main_no_results));
            emptyDetail.setText(filtered ? text(R.string.main_try_using_fewer_filters_or_changing_your_search)
                    : text(R.string.main_try_part_of_the_title_the_author_s_last));
            if (filtered) emptyAction(emptyPrimary, text(R.string.main_reset_filters), () -> {
                mediaFilter = 0;
                applyBrowseFilters("", "", Collections.emptySet(), CatalogDb.ORDER_DEFAULT);
            });
            if (!query.isEmpty()) emptyAction(filtered ? emptySecondary : emptyPrimary,
                    text(R.string.main_clear_query), () -> search.setText(""));
            else if (!filtered && !authorFilter.isEmpty()) emptyAction(emptyPrimary,
                    text(R.string.main_back_to_catalog), this::leaveAuthor);
        }
    }

    private void pick(int action) {
        if (running != null) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(intent, action);
        } catch (ActivityNotFoundException error) {
            showStatus(text(R.string.main_android_could_not_find_an_app_to_pick_files), true, null);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) {
            if (request == SAVE_DOCUMENT) discardPending();
            return;
        }
        Uri uri = data.getData();
        switch (request) {
            case PICK_TORRENT: importBundle(uri, null); break;
            case PICK_SOURCE_PART:
                String destination = nextPartSource;
                nextPartSource = null;
                if (destination != null) importBundle(uri, destination);
                break;
            case PICK_INDEX: importIndex(uri); break;
            case PICK_FB2: chooseLocalFormat(uri); break;
            case PICK_RATING_PACK: importRatingPack(uri); break;
            case SAVE_DOCUMENT: savePending(uri, data.getFlags()); break;
            default: break;
        }
    }

    private void importBundle(Uri input, String mergeInto) {
        if (bookCard != null) bookCard.close();
        runIndexIntake(text(R.string.main_looking_for_libraries_in_the_file), task -> {
            File staging = transfers.newOperationDirectory();
            try {
                File bundle = new File(staging, "source");
                copyDocument(input, bundle, TorrentCollectionImport.MAX_COLLECTION_BYTES);
                List<TorrentCollectionImport.Source> found = TorrentCollectionImport.discover(bundle,
                        documentName(input), torrentFolder(), count -> task.transfer(text(R.string.main_source_files_found) + count));
                List<SourceRegistry.Source> connected = sourceRegistry.addBundle(found, mergeInto);
                if (connected.isEmpty()) {
                    throw new IOException(text(R.string.main_no_supported_sources_found));
                }
                int skipped = 0;
                for (TorrentCollectionImport.Source entry : found) {
                    if (entry.issue != null) skipped++;
                }
                automaticIndex.enqueue(connected);
                String note = skipped == 0 ? null : text(R.string.main_sources_import_result, connected.size(), skipped);
                task.success(note, () -> {
                    if (mergeInto == null) {
                        tab = TAB_CATALOG;
                        selectScope(null);
                        updateTab();
                    }
                    refreshCatalogues();
                });
            } finally {
                BookTransfers.deleteTree(staging);
            }
        });
    }

    private void openTorrentLibrary(SourceRegistry.Source target, Runnable after) {
        if (bookCard != null) bookCard.close();
        run(text(R.string.main_opening_source), task -> {
            TorrentLibrary opened = new TorrentLibrary(target, torrentFolder());
            task.success(null, () -> {
                library = opened;
                after.run();
            });
        });
    }

    private void chooseLibraryIndex(TorrentLibrary opened) {
        library = opened;
        runIndexIntake(text(R.string.main_checking_available_indexes), task -> {
            File staging = transfers.newOperationDirectory();
            try {
                List<TorrentLibrary.Member> options = opened.indices(part ->
                        transfers.ranges(task, part.file, part.meta, staging, text(R.string.main_disk_image_contents), true), true);
                if (options.isEmpty()) {
                    task.success(text(R.string.main_there_is_no_inpx_file_in_this_torrent_you), () -> pick(PICK_INDEX));
                    return;
                }
                String[] names = new String[options.size()];
                for (int i = 0; i < names.length; i++) names[i] = options.get(i).name();
                task.success(text(R.string.main_indexes_found) + options.size() + ".", () ->
                        new AlertDialog.Builder(this).setTitle(text(R.string.main_choose_inpx)).setItems(names, (dialog, selection) -> {
                            runIndexIntake(text(R.string.main_reading_the_selected_index), indexTask -> {
                                automaticIndex.enqueueTorrentIndex(opened.source, options.get(selection).token());
                                indexTask.success(text(R.string.main_index_queued), null);
                            });
                        }).setNegativeButton(text(R.string.main_cancel), null).show());
            } finally {
                BookTransfers.deleteTree(staging);
            }
        });
    }

    private void importIndex(Uri input) {
        TorrentLibrary opened = library;
        if (opened == null) return;
        runIndexIntake(text(R.string.main_reading_the_inpx_catalog), task -> {
            File staging = File.createTempFile("index-", ".inpx", getCacheDir());
            try {
                copyDocument(input, staging, MAX_INDEX_BYTES);
                automaticIndex.enqueueLocalIndex(opened.source, staging);
                task.success(text(R.string.main_index_queued), null);
            } finally {
                staging.delete();
            }
        });
    }

    private void updateCatalogCover(String source, Inpx.Book book, android.graphics.Bitmap image) {
        for (int i = 0; i < list.getChildCount(); i++) {
            BookRow row = (BookRow) list.getChildAt(i).getTag();
            CatalogSearch.Hit hit = bookHits.get(row.shown);
            if (hit == null || !source.equals(hit.sourceKey) || !book.sameBook(hit.book)) continue;
            if (row.request != null) row.request.cancel();
            row.request = null;
            row.cover.setImageBitmap(image);
        }
    }

    private void chooseDownload(Inpx.Book book) {
        chooseDownload(bookHits.get(book));
    }

    private void chooseDownload(CatalogSearch.Hit hit) {
        if (hit == null || running != null) return;
        List<CatalogSearch.Source> connected = CatalogSearch.cardSources(allSearchSources(),
                tab == TAB_CATALOG ? scopeId : null, hit);
        if (connected.isEmpty()) return;
        dismissKeyboard();
        if (bookCard != null) bookCard.close();
        int request = ++cardRequest;
        workers.details.execute(() -> {
            if (request != cardRequest) return;
            try {
                List<CatalogSearch.Hit> variants = CatalogSearch.variants(connected, hit, bookDetails::isbn);
                String hitLanguage = BookLanguages.key(hit.book.language);
                List<CatalogSearch.Hit> sameLanguage = new ArrayList<>();
                List<CatalogSearch.Hit> fb2 = new ArrayList<>();
                for (CatalogSearch.Hit candidate : variants) {
                    if (!hitLanguage.equals(BookLanguages.key(candidate.book.language))) continue;
                    sameLanguage.add(candidate);
                    if (BookMedia.convertible(candidate.book)) fb2.add(candidate);
                }
                CatalogSearch.Hit textAnchor = DownloadOptions.preferred(fb2.isEmpty() ? sameLanguage : fb2, false, null);
                CatalogSearch.Hit anchor = textAnchor != null ? textAnchor : DownloadOptions.preferred(sameLanguage, true, null);
                if (anchor == null) anchor = hit;
                Inpx.Book anchorBook = anchor.book;
                CatalogSearch.Source seriesSource = anchor.source;
                String key = anchor.sourceKey;
                boolean needsMetadata = database(key).needsMetadataBackfill(key);
                BookCardDialog.WorkChoices options = workChoices(connected, variants, anchorBook, key);
                post(() -> {
                    if (request != cardRequest || running != null || auxiliaryPage != 0) return;
                    bookCard = new BookCardDialog(this, appearance,
                            (book, result) -> requestSeries(key, book, result),
                            (book, progress, result) -> requestAnnotation(seriesSource.sourceId, key, book, progress, result),
                            (book, number, result) -> saveBookNumber(key, book, number, result),
                            (book, fetch, result) -> requestBookRating(key, book, fetch, result), this::showAuthor, this::showGenre,
                            (book, format) -> download(seriesSource.sourceId, book, format), needsMetadata,
                            () -> chooseLibraryIndexForSource(seriesSource.sourceId));
                    bookCard.setCoverSource(key, (book, isbn, loaded) -> {
                        // The series anchor may be an FB2 from another library. Prefer the actual
                        // catalog edition for the opening card, then follow the series source.
                        boolean original = book == anchorBook && (BookMedia.convertible(hit.book)
                                || BookMedia.extension(hit.book.file).equals("epub"));
                        Inpx.Book edition = original ? hit.book : book;
                        CatalogSearch.Source source = original ? hit.source : seriesSource;
                        BookCovers covers = BookCovers.get(this);
                        return covers.loadCard(source.sourceKey, edition, isbn,
                                (item, online) -> transfers.readCover(source.sourceId, item, online,
                                        () -> catalogStarted && covers.canDownloadPieces()),
                                bitmap -> {
                                    loaded.loaded(bitmap);
                                    if (bitmap != null) updateCatalogCover(source.sourceKey, edition, bitmap);
                                });
                    });
                    bookCard.setSeriesChoices((book, callback) -> loadSeriesChoices(connected, seriesSource, book, callback));
                    bookCard.show(anchorBook, options);
                });
            } catch (RuntimeException error) {
                post(() -> {
                    if (request == cardRequest && running == null) {
                        showStatus(safeMessage(error, text(R.string.main_could_not_open_this_book_s_source)), true, null);
                    }
                });
            }
        });
    }

    private void loadSeriesChoices(List<CatalogSearch.Source> connected, CatalogSearch.Source seriesSource,
                                   Inpx.Book book,
                                   Consumer<BookCardDialog.WorkChoices> callback) {
        workers.details.execute(() -> {
            try {
                List<CatalogSearch.Hit> variants = CatalogSearch.variants(connected, seriesSource, book, bookDetails::isbn);
                if (variants.isEmpty()) {
                    post(() -> callback.accept(null));
                    return;
                }
                BookCardDialog.WorkChoices options = workChoices(connected, variants, book, seriesSource.sourceKey);
                post(() -> callback.accept(options));
            } catch (RuntimeException error) {
                Log.w("KnigoTorrent", "Series edition choices unavailable", error);
                post(() -> callback.accept(null));
            }
        });
    }

    private void chooseLibraryIndexForSource(String sourceId) {
        SourceRegistry.Source entry = sourceRegistry.find(sourceId);
        if (entry != null) openTorrentLibrary(entry, () -> chooseLibraryIndex(library));
        else showStatus(text(R.string.main_this_book_s_source_has_been_removed), true, null);
    }

    private BookCardDialog.WorkChoices workChoices(List<CatalogSearch.Source> connected,
                                                   List<CatalogSearch.Hit> variants, Inpx.Book book, String key) {
        CatalogSearch.Hit first = variants.get(0);
        SeriesOrder.CollectionEdition edition = first.collection;
        List<ShelfFiles.Item> shelf = ShelfFiles.items(this);
        List<BookCardDialog.LanguageChoice> languages = languageChoices(variants, shelf, edition);
        List<BookCardDialog.CollectionChoice> collections = new ArrayList<>();
        if (edition == null) {
            for (CatalogSearch.CollectedEdition collection :
                    CatalogSearch.collections(connected, book, key, bookDetails::isbn)) {
                SeriesOrder.CollectionEdition proof = collection.hits.get(0).collection;
                String contents = String.join(" · ", collection.contents);
                for (BookCardDialog.LanguageChoice choice : languageChoices(collection.hits, shelf, proof)) {
                    collections.add(new BookCardDialog.CollectionChoice(collection.title, contents, choice));
                }
            }
        }
        String title = edition != null ? edition.title : first.workTitle;
        String contents = edition == null ? "" : String.join(" · ", edition.contents);
        return new BookCardDialog.WorkChoices(title, languages, bookDetails.isbn(key, book), collections, contents);
    }

    private List<BookCardDialog.LanguageChoice> languageChoices(List<CatalogSearch.Hit> variants,
                                                                List<ShelfFiles.Item> shelf,
                                                                SeriesOrder.CollectionEdition edition) {
        Map<String, List<CatalogSearch.Hit>> byLanguage = new LinkedHashMap<>();
        for (CatalogSearch.Hit variant : variants) {
            byLanguage.computeIfAbsent(BookLanguages.key(variant.book.language), unused -> new ArrayList<>()).add(variant);
        }
        List<BookCardDialog.LanguageChoice> languages = new ArrayList<>();
        for (Map.Entry<String, List<CatalogSearch.Hit>> entry : byLanguage.entrySet()) {
            languages.add(languageChoices(entry.getKey(), entry.getValue(), shelf, edition));
        }
        return languages;
    }

    private BookCardDialog.LanguageChoice languageChoices(String language, List<CatalogSearch.Hit> variants,
                                                           List<ShelfFiles.Item> shelf,
                                                           SeriesOrder.CollectionEdition edition) {
        List<BookCardDialog.DownloadChoice> text = new ArrayList<>();
        for (DownloadOptions.Choice option : DownloadOptions.choices(variants, false, null)) {
            CatalogSearch.Hit preferred = option.candidates.get(0);
            long size = option.operationFor(preferred) == Format.ORIGINAL ? preferred.book.size : 0L;
            text.add(downloadChoice(option, option.label, option.extension, size, shelf, variants, language, edition));
        }
        List<DownloadOptions.Choice> audio = DownloadOptions.choices(variants, true, null);
        BookCardDialog.DownloadChoice audioChoice = null;
        if (!audio.isEmpty()) {
            DownloadOptions.Choice recording = audio.get(0);
            Inpx.Book preferred = recording.candidates.get(0).book;
            audioChoice = downloadChoice(recording, text(R.string.book_audio_book), BookMedia.extension(preferred.file),
                    preferred.size, shelf, variants, language, edition);
        }
        return new BookCardDialog.LanguageChoice(language, text, audioChoice,
                openSaved(shelf, variants, language, edition, ""));
    }

    private BookCardDialog.DownloadChoice downloadChoice(DownloadOptions.Choice option, String label, String extension,
            long size, List<ShelfFiles.Item> shelf, List<CatalogSearch.Hit> variants, String language,
            SeriesOrder.CollectionEdition edition) {
        Set<String> sources = new LinkedHashSet<>();
        for (CatalogSearch.Hit candidate : option.candidates) {
            IndexedSource source = indexedSource(candidate.sourceId);
            if (source != null) sources.add(source.source.name);
        }
        boolean original = option.operationFor(option.candidates.get(0)) == Format.ORIGINAL;
        String detail = text(original ? R.string.main_original_format : R.string.main_converted_format);
        if (!sources.isEmpty()) detail += " · " + String.join(" / ", sources);
        return new BookCardDialog.DownloadChoice(label, extension, size, detail,
                () -> extension.isEmpty() ? null : openSaved(shelf, variants, language, edition, extension),
                () -> download(option, language, edition));
    }

    private Runnable openSaved(List<ShelfFiles.Item> shelf, List<CatalogSearch.Hit> variants, String language,
                               SeriesOrder.CollectionEdition edition, String extension) {
        Set<String> identities = new LinkedHashSet<>();
        for (CatalogSearch.Hit variant : variants) {
            String author = authorKey(variant.book.author);
            String displayTitle = variant.workIsCollection ? variant.book.title : variant.workTitle;
            String title = CatalogDb.normalize(edition == null ? displayTitle : BookTransfers.collectionFileTitle(edition));
            if (title.isEmpty() || author.isEmpty()) continue;
            identities.add(title + '\0' + author);
            if (edition == null && !variant.workIsCollection) {
                String localized = SeriesOrder.localizedBookTitle(variant.book,
                        bookDetails.isbn(variant.sourceKey, variant.book));
                if (!localized.isEmpty()) identities.add(CatalogDb.normalize(localized) + '\0' + author);
            }
        }
        ShelfFiles.Item audio = null;
        for (ShelfFiles.Item item : shelf) {
            if (!extension.isEmpty() && !extension.equals(BookMedia.extension(SavedNames.normalized(item.name)))) continue;
            if (!language.equals(BookLanguages.key(item.language))
                    || !identities.contains(CatalogDb.normalize(item.coverTitle) + '\0' + authorKey(item.author))) continue;
            if (!item.audio()) return () -> shelfScreen.openSaved(item);
            if (audio == null) audio = item;
        }
        ShelfFiles.Item savedAudio = audio;
        return savedAudio == null ? null : () -> shelfScreen.openSaved(savedAudio);
    }

    private static String authorKey(String name) {
        String[] terms = CatalogDb.normalize(name).split(" +");
        java.util.Arrays.sort(terms);
        return String.join(" ", terms);
    }

    private boolean showingRatings() {
        return catalogStarted && tab == TAB_CATALOG && auxiliaryPage == 0
                && sortOrder == CatalogDb.ORDER_RATING && !books.isEmpty() && !catalogScrolling;
    }

    private void scheduleListRatings() {
        if (!ratingPassPending || listRatingTask != null || !showingRatings()) return;
        main.removeCallbacks(autoRatings);
        main.postDelayed(autoRatings, 750);
    }

    private void stopListRatings() {
        main.removeCallbacks(autoRatings);
        listRatingGeneration++;
        if (listRatingTask != null) listRatingTask.cancel(true);
        listRatingTask = null;
        ratingPassPending = true;
        ratingsButton.setText(R.string.main_refresh_ratings_in_this_list);
    }

    private void loadRatings(boolean manual) {
        if (listRatingTask != null || running != null || !showingRatings()) return;
        if (!manual && (!ratingPassPending || !preferences.getBoolean(LIST_RATINGS, true))) return;
        main.removeCallbacks(autoRatings);
        ratingPassPending = false;
        android.net.ConnectivityManager manager = getSystemService(android.net.ConnectivityManager.class);
        if (manager == null || manager.getActiveNetwork() == null) {
            ratingsButton.setText(R.string.main_ratings_offline);
            return;
        }
        int first = Math.max(0, firstVisibleBook());
        List<CatalogSearch.Hit> page = new ArrayList<>();
        for (int i = first; i < books.size() && i < first + 60; i++) page.add(bookHits.get(books.get(i)));
        List<CatalogSearch.Source> sources = manual ? searchSources() : Collections.emptyList();
        CatalogSearch.Query criteria = searchCriteria(sortOrder);
        int generation = ++listRatingGeneration;
        ratingsButton.setText(R.string.main_looking_up_ratings);
        CatalogRatingBatch batch = new CatalogRatingBatch();
        int[] displayed = {0};
        listRatingTask = workers.ratingRequests.submit(() -> {
            try (RatingQueue queue = new RatingQueue(bookDetails, null)) {
                batch.run(page, sources, criteria, queue,
                        (position, total) -> {
                            int found = batch.found;
                            post(() -> {
                                if (generation != listRatingGeneration) return;
                                ratingsButton.setText(text(R.string.main_checking_ratings, position, total, found));
                                if (found > displayed[0]) {
                                    displayed[0] = found;
                                    scheduleScoreSync();
                                }
                            });
                        });
            } catch (IOException | RuntimeException error) {
                if (Thread.currentThread().isInterrupted()) return;
                batch.errors++;
            }
            post(() -> {
                if (generation != listRatingGeneration) return;
                listRatingTask = null;
                if (batch.errors > 0) ratingsButton.setText(text(R.string.main_ratings_retry, batch.found));
                else if (batch.checked > 0) ratingsButton.setText(text(R.string.main_ratings_checked_count,
                        batch.found, batch.checked));
                else ratingsButton.setText(manual ? R.string.main_no_new_books_in_this_list_to_check
                        : R.string.main_refresh_ratings_in_this_list);
                if (batch.found > displayed[0]) scheduleScoreSync();
                scheduleListRatings();
            });
        });
    }

    private Runnable requestBookRating(String sourceKey, Inpx.Book book, boolean fetch,
                                       BiConsumer<CatalogDb.Rating, String> result) {
        if (isDestroyed()) return () -> {};
        Task task = new Task(null);
        (fetch ? workers.ratingRequests : workers.details).execute(() -> {
            task.enter();
            try {
                if (task.cancelled) return;
                CatalogDb catalog = database(sourceKey);
                CatalogDb.Rating rating = catalog.rating(sourceKey, book);
                if (!fetch && obsoleteUnmatched(rating)) rating = null;
                if (fetch && shouldFetchRating(sourceKey, book, rating)) {
                    CatalogDb.Rating previous = rating;
                    try {
                        rating = BookRatings.fetch(bookDetails, sourceKey, book, null);
                    } catch (IOException error) {
                        if (task.cancelled) return;
                        replyRating(task, result, previous, safeMessage(error, text(R.string.main_could_not_retrieve_the_rating)));
                        return;
                    }
                    if (catalog.saveRating(sourceKey, rating) > 0) {
                        refreshRatingList();
                    } else {
                        rating = catalog.rating(sourceKey, book);
                    }
                }
                replyRating(task, result, rating, null);
            } catch (RuntimeException error) {
                replyRating(task, result, null, text(R.string.main_could_not_read_ratings));
            } finally {
                task.exit();
            }
        });
        return task::cancel;
    }

    private void replyRating(Task task, BiConsumer<CatalogDb.Rating, String> result,
                             CatalogDb.Rating rating, String error) {
        post(() -> {
            if (!task.cancelled) result.accept(rating, error);
        });
    }

    private boolean shouldFetchRating(String sourceKey, Inpx.Book book, CatalogDb.Rating rating) {
        if (rating == null) return true;
        if ("edition".equals(rating.provider)) {
            return BookRatings.blockedReason(book, bookDetails.isbn(sourceKey, book)) == null;
        }
        if (rating.score == null) return !"collection".equals(rating.provider);
        long age = System.currentTimeMillis() - rating.checkedAt;
        return age < 0 || age >= RATING_RECHECK;
    }

    private static boolean obsoleteUnmatched(CatalogDb.Rating rating) {
        if (rating == null || rating.score != null) return false;
        long age = System.currentTimeMillis() - rating.checkedAt;
        return rating.provider.isEmpty() || CatalogDb.LEGACY_UNMATCHED_RATING.equals(rating.provider)
                || (CatalogDb.UNMATCHED_RATING.equals(rating.provider)
                && (age < 0 || age >= UNRATED_RECHECK));
    }

    private void refreshRatingList() {
        post(this::scheduleScoreSync);
    }

    private boolean canSyncScores() {
        return catalogStarted && tab == TAB_CATALOG && auxiliaryPage == 0
                && !catalogScrolling && !books.isEmpty() && !isDestroyed();
    }

    private void scheduleScoreSync() {
        if (!canSyncScores()) return;
        if (readingScores) {
            scoresPending = true;
            return;
        }
        main.removeCallbacks(syncScores);
        main.postDelayed(syncScores, 150);
    }

    private void readVisibleScores() {
        if (!canSyncScores()) return;
        int first = Math.max(0, list.getFirstVisiblePosition());
        int end = Math.min(books.size(), Math.max(first + 1, list.getLastVisiblePosition() + 1));
        List<CatalogSearch.Hit> visible = new ArrayList<>();
        for (int i = first; i < end; i++) visible.add(bookHits.get(books.get(i)));
        int generation = pager.generation();
        readingScores = true;
        workers.details.execute(() -> {
            Map<CatalogSearch.Hit, CatalogSearch.Hit> updates;
            try {
                updates = CatalogSearch.ratingUpdates(visible);
            } catch (RuntimeException error) {
                Log.w("KnigoTorrent", "Visible ratings", error);
                updates = Collections.emptyMap();
            }
            Map<CatalogSearch.Hit, CatalogSearch.Hit> changes = updates;
            post(() -> {
                readingScores = false;
                if (generation == pager.generation() && canSyncScores() && !changes.isEmpty()) {
                    applyScores(changes);
                }
                if (scoresPending) {
                    scoresPending = false;
                    scheduleScoreSync();
                }
            });
        });
    }

    private void applyScores(Map<CatalogSearch.Hit, CatalogSearch.Hit> changes) {
        // A row may have been recycled or replaced while SQLite was reading the scores.
        for (int i = 0; i < list.getChildCount(); i++) {
            BookRow row = (BookRow) list.getChildAt(i).getTag();
            CatalogSearch.Hit updated = changes.get(bookHits.get(row.shown));
            if (updated == null) continue;
            bookHits.put(row.shown, updated);
            bindScore(row.score, updated.rating);
        }
    }

    private void bindScore(TextView score, CatalogDb.Rating rating) {
        boolean rated = rating != null && rating.score != null;
        score.setVisibility(rated ? View.VISIBLE : View.INVISIBLE);
        score.setText(rated ? shortRating(rating) : "");
        score.setContentDescription(rated ? BookCardDialog.ratingLabel(rating) : null);
        score.setOnClickListener(rated ? view -> BookCardDialog.openRatingSource(this, rating) : null);
    }

    private void requestSeries(String key, Inpx.Book book, Consumer<SeriesOrder.Result> result) {
        workers.details.execute(() -> {
            try {
                List<Inpx.Book> all = new ArrayList<>();
                List<Inpx.Book> page;
                int offset = 0;
                do {
                    page = database(key).booksInSeries(key, book, 200, offset);
                    offset += page.size();
                    all.addAll(page);
                } while (page.size() == 200 && !Thread.currentThread().isInterrupted());

                for (String author : SeriesOrder.authorAliases(book)) {
                    offset = 0;
                    do {
                        page = database(key).booksByAuthor(key, author, 200, offset);
                        offset += page.size();
                        all.addAll(page);
                    } while (page.size() == 200 && !Thread.currentThread().isInterrupted());
                }

                Map<String, BookDetailsStore.OrderInfo> metadata = bookDetails.orderedMetadata(key);
                SeriesOrder.Result arranged = SeriesOrder.arrange(book, all, candidate -> {
                    BookDetailsStore.OrderInfo info = metadata.get(BookDetailsStore.key(candidate));
                    return info == null ? null : info.manual;
                }, candidate -> {
                    BookDetailsStore.OrderInfo info = metadata.get(BookDetailsStore.key(candidate));
                    return info == null ? null : info.embedded;
                }, candidate -> {
                    BookDetailsStore.OrderInfo info = metadata.get(BookDetailsStore.key(candidate));
                    return info == null ? null : info.isbn;
                }, candidate -> WorkIdentity.of("", candidate).collection);
                post(() -> result.accept(arranged));
            } catch (RuntimeException error) {
                Log.e("KnigoTorrent", "Series lookup", error);
                post(() -> result.accept(null));
            }
        });
    }

    private void saveBookNumber(String key, Inpx.Book book, BigDecimal number, Consumer<Boolean> result) {
        workers.details.execute(() -> {
            try {
                bookDetails.setManualNumber(key, book, number);
                post(() -> result.accept(true));
            } catch (RuntimeException error) {
                Log.e("KnigoTorrent", "Book number update", error);
                post(() -> result.accept(false));
            }
        });
    }

    private Runnable requestAnnotation(String sourceId, String key, Inpx.Book book,
                                       Consumer<String> progress, BiConsumer<String, String> result) {
        if (isDestroyed()) return () -> {};
        cancelAnnotationTask();
        Task task = new Task(progress);
        annotationTask = task;
        task.timeout = () -> {
            if (annotationTask != task || task.cancelled || isDestroyed()) return;
            cancelAnnotationTask();
            result.accept(null, text(R.string.main_timed_out_while_loading_the_description));
        };
        main.postDelayed(task.timeout, ANNOTATION_DEADLINE_MILLIS);
        workers.annotations.execute(() -> {
            task.enter();
            try {
                TorrentRanges.checkInterrupted();
                String value = annotations.find(task::update, sourceId, key, book);
                post(() -> {
                    if (!task.cancelled) result.accept(value, null);
                });
            } catch (Exception | LinkageError error) {
                if (!task.cancelled) {
                    String message = safeMessage(error, text(R.string.main_could_not_read_the_description));
                    post(() -> {
                        if (!task.cancelled) result.accept(null, message);
                    });
                }
            } finally {
                main.removeCallbacks(task.timeout);
                task.exit();
                post(() -> {
                    if (annotationTask == task) annotationTask = null;
                });
            }
        });
        return () -> {
            task.cancel();
            if (annotationTask == task) annotationTask = null;
        };
    }

    private void cancelAnnotationTask() {
        if (annotationTask == null) return;
        annotationTask.cancel();
        annotationTask = null;
    }

    private void download(String sourceId, Inpx.Book book, Format format) {
        run(BookMedia.audio(book) ? text(R.string.main_preparing_audiobook) : text(R.string.main_preparing_book),
                task -> {
                    TorrentLibrary source = transfers.openDownloadSource(sourceId);
                    String key = source.primary.meta.key;
                    String language = BookLanguages.key(book.language);
                    WorkIdentity work = WorkIdentity.of(key, book);
                    SeriesOrder.CollectionEdition edition =
                            SeriesOrder.confirmedCollection(book, bookDetails.isbn(key, book));
                    String title = edition == null
                            ? transfers.editionTitle(book, key, language, work.collection ? book.title : work.title)
                            : BookTransfers.collectionFileTitle(edition);
                    downloadBook(task, source, book, format, title, language);
                });
    }

    private void download(DownloadOptions.Choice choice, String language, SeriesOrder.CollectionEdition edition) {
        String displayTitle = edition == null ? choice.candidates.get(0).workTitle : edition.title;
        run(displayTitle + "\n" + text(edition == null ? R.string.main_preparing_download : R.string.main_preparing_collection),
                task -> transfers.download(task, choice, language, edition,
                        (source, book, format, title) -> downloadBook(task, source, book, format, title, language)));
    }

    private void downloadBook(Task task, TorrentLibrary opened, Inpx.Book book, Format format,
                              String title, String language) throws IOException {
        if (!BookLanguages.key(book.language).equals(language)) {
            throw new IOException(text(R.string.main_this_edition_is_in_a_different_language));
        }
        task.downloadTitle = title + " · " + opened.source.name;
        task.update(text(R.string.main_preparing_download));
        task.cover = new CoverIdentity(title, book.author, language,
                WorkIdentity.of(opened.primary.meta.key, book).key, book.genre);
        boolean fictionBook = BookMedia.convertible(book);
        boolean convert = format == Format.EPUB || format == Format.TXT;
        File staging = transfers.newOperationDirectory();
        try {
            List<TorrentLibrary.Member> files = opened.direct(book.file,
                    part -> transfers.ranges(task, part.file, part.meta, staging, text(R.string.main_contents), true));
            if (!files.isEmpty()) {
                if (!fictionBook) {
                    saveDirect(task, title, files, staging);
                    return;
                }
                File original = new File(staging, "book.fb2");
                TorrentLibrary.Member direct = files.get(0);
                try (TorrentRanges data = transfers.ranges(task, direct.part.file, direct.part.meta, staging, text(R.string.main_book_179), true);
                     OutputStream output = new FileOutputStream(original)) {
                    direct.copy(data, convert ? new BookTransfers.BoundedOutput(output) : output);
                }
                saveDownloadedFb2(task, original, title, language, format);
                return;
            }
            List<TorrentLibrary.Member> archives = transfers.findArchives(task, opened, book, staging);
            if (!fictionBook) {
                String extension = BookMedia.extension(book.file);
                String name = exportName(title, extension);
                String mime = BookMedia.mime(extension);
                saveOriginal(task, name, mime, mime.startsWith("audio/") ? "Аудиокниги" : "",
                        output -> transfers.extractFromCandidates(task, archives, book.file, staging, output));
            } else {
                File fb2 = new File(staging, "book.fb2");
                try (OutputStream out = new FileOutputStream(fb2)) {
                    transfers.extractFromCandidates(task, archives, book.file, staging, convert ? new BookTransfers.BoundedOutput(out) : out);
                }
                saveDownloadedFb2(task, fb2, title, language, format);
            }
        } finally {
            BookTransfers.deleteTree(staging);
        }
    }

    private void saveDownloadedFb2(Task task, File file, String title, String language, Format format)
            throws IOException {
        Fb2Metadata metadata = null;
        try (InputStream input = new FileInputStream(file)) {
            metadata = Fb2Metadata.read(input);
        } catch (IOException unreadable) {
            TorrentRanges.checkInterrupted();
        }
        if (metadata != null) {
            String actual = BookLanguages.key(metadata.language);
            if (!language.isEmpty() && !actual.isEmpty() && !language.equals(actual)) {
                throw new IOException(text(R.string.main_the_file_lists_a_different_language) + FilterLabels.language(actual) + ".");
            }
            if ("ru".equals(language) && !hasCyrillic(title) && hasCyrillic(metadata.title)) {
                title = metadata.title;
                task.cover = new CoverIdentity(title, task.cover.author, language,
                        task.cover.workKey, task.cover.genres);
            }
        }
        if (format == Format.ORIGINAL || format == Format.FB2) {
            saveOriginal(task, exportName(title, "fb2"), BookMedia.mime("fb2"), "", output -> copy(file, output));
        } else {
            saveBook(task, file, title, format, title);
        }
    }

    private static boolean hasCyrillic(String value) {
        return value.codePoints().anyMatch(codePoint -> Character.UnicodeScript.of(codePoint)
                == Character.UnicodeScript.CYRILLIC);
    }

    private void saveDirect(Task task, String title, List<TorrentLibrary.Member> files, File staging)
            throws IOException {
        if (files.size() == 1) {
            TorrentLibrary.Member single = files.get(0);
            String mime = BookMedia.mime(BookMedia.extension(single.path));
            try (TorrentRanges data = transfers.ranges(task, single.part.file, single.part.meta, staging, text(R.string.main_book_179), true)) {
                saveOriginal(task, exportName(title, BookMedia.extension(single.name())), mime,
                        mime.startsWith("audio/") ? "Аудиокниги" : "", output -> single.copy(data, output));
            }
            return;
        }
        if (Build.VERSION.SDK_INT < 29) {
            throw new IOException(text(R.string.main_saving_books_split_across_multiple_files_requires_android_10));
        }
        TorrentLibrary.Member first = files.get(0);
        String folder = "Аудиокниги/" + filename(title);
        List<Uri> saved = new ArrayList<>();
        try (TorrentRanges data = transfers.ranges(task, first.part.file, first.part.meta, staging, text(R.string.book_audio_book), true)) {
            int index = 0;
            for (TorrentLibrary.Member member : files) {
                TorrentRanges.checkInterrupted();
                String name = safeNativeName(member.name());
                String mime = BookMedia.mime(BookMedia.extension(member.path));
                task.update(text(R.string.main_part_number, ++index, files.size(), name));
                saved.add(saveToDownloads(name, mime, folder, output -> member.copy(data, output)));
            }
            TorrentRanges.checkInterrupted();
        } catch (IOException | RuntimeException failure) {
            for (Uri uri : saved) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        List<String> names = new ArrayList<>();
        List<String> mimes = new ArrayList<>();
        for (TorrentLibrary.Member member : files) {
            names.add(SavedNames.read(getContentResolver(), saved.get(names.size()), safeNativeName(member.name())));
            mimes.add(BookMedia.mime(BookMedia.extension(member.path)));
        }
        ShelfFiles.recordGroup(this, saved, names, mimes, title, task.cover.title, task.cover.author, task.cover.language);
        ReadingTaste.record(this, task.cover.workKey, task.cover.genres);
        Uri uri = saved.get(0);
        String mime = BookMedia.mime(BookMedia.extension(first.path));
        task.success(text(R.string.main_parts_saved) + files.size() + " · " + title, () -> showBook(uri, mime));
    }

    private static String exportName(String title, String extension) {
        return filename(title) + (extension.isEmpty() ? "" : "." + extension);
    }

    private static String safeNativeName(String original) {
        String extension = BookMedia.extension(original);
        String stem = extension.isEmpty() ? original : original.substring(0, original.length() - extension.length() - 1);
        return exportName(stem, extension);
    }

    @FunctionalInterface
    private interface FileWriter {
        void write(OutputStream output) throws IOException;
    }

    private void saveOriginal(Task task, String name, String mime, String folder, FileWriter writer)
            throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            Uri uri = saveToDownloads(name, mime, folder, writer);
            String actual = SavedNames.read(getContentResolver(), uri, name);
            recordFile(uri, actual, mime, task.cover);
            task.success(text(R.string.main_saved) + actual, () -> showBook(uri, mime));
            return;
        }
        File ready = File.createTempFile("original-", ".part", getCacheDir());
        boolean success = false;
        try (OutputStream output = new FileOutputStream(ready)) {
            writer.write(output);
            success = true;
        } finally {
            if (!success) ready.delete();
        }
        task.success(text(R.string.main_file_ready_to_save), () -> pickDestination(ready, name, Format.ORIGINAL, mime, task.cover));
    }

    private void chooseLocalFormat(Uri input) {
        new AlertDialog.Builder(this)
                .setTitle(text(R.string.main_convert_a_local_fb2_file))
                .setItems(new String[]{text(R.string.main_epub_e_book), text(R.string.main_txt_plain_text)}, (dialog, choice) -> {
                    Format format = choice == 0 ? Format.EPUB : Format.TXT;
                    run(text(R.string.main_reading_fb2), task -> {
                        File file = File.createTempFile("local-", ".fb2", getCacheDir());
                        try {
                            copyDocument(input, file, BookTransfers.MAX_FB2_BYTES);
                            saveBook(task, file, documentName(input), format);
                        } finally {
                            file.delete();
                        }
                    });
                })
                .setNegativeButton(text(R.string.main_cancel), null)
                .show();
    }

    private void saveBook(Task task, File original, String title, Format format) throws IOException {
        saveBook(task, original, title, format, null);
    }

    private void saveBook(Task task, File original, String title, Format format, String embeddedTitle) throws IOException {
        TorrentRanges.checkInterrupted();
        task.update(format == Format.FB2 ? text(R.string.main_saving_fb2) : text(R.string.main_converting_to) + format.name() + "…");
        File converted = File.createTempFile("export-", "." + format.extension, getCacheDir());
        boolean retain = false;
        try {
            try (OutputStream output = new FileOutputStream(converted)) {
                if (format == Format.EPUB) Fb2Converter.toEpub(original, output, embeddedTitle);
                else if (format == Format.TXT) Fb2Converter.toText(original, output, embeddedTitle);
                else copy(original, output);
            }
            TorrentRanges.checkInterrupted();
            String name = filename(title) + "." + format.extension;
            if (Build.VERSION.SDK_INT >= 29) {
                Uri uri = saveToDownloads(name, format.mime, "", output -> copy(converted, output));
                String actual = SavedNames.read(getContentResolver(), uri, name);
                recordFile(uri, actual, format.mime, task.cover);
                task.success(text(R.string.main_saved_to_downloads) + actual, () -> showBook(uri, format.mime));
            } else {
                retain = true;
                task.success(text(R.string.main_book_ready_to_save), () -> pickDestination(converted, name, format, format.mime, task.cover));
            }
        } finally {
            if (!retain) converted.delete();
        }
    }

    @android.annotation.TargetApi(29)
    private Uri saveToDownloads(String name, String mime, String folder, FileWriter writer) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Книготор"
                + (folder.isEmpty() ? "" : "/" + folder));
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String requested = SavedNames.prepare(getContentResolver(), collection, values, name);
        Uri uri = getContentResolver().insert(collection, values);
        if (uri == null) throw new IOException(text(R.string.main_could_not_create_a_file_in_downloads));
        boolean saved = false;
        try {
            try (OutputStream output = getContentResolver().openOutputStream(uri, "w")) {
                if (output == null) throw new IOException(text(R.string.main_could_not_open_the_file_for_writing));
                writer.write(output);
            }
            TorrentRanges.checkInterrupted();
            ContentValues finish = new ContentValues();
            finish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (getContentResolver().update(uri, finish, null, null) != 1) {
                throw new IOException(text(R.string.main_android_did_not_confirm_that_the_book_was_saved));
            }
            saved = true;
            SavedNames.adjustSuffix(getContentResolver(), uri, requested);
            return uri;
        } finally {
            if (!saved) getContentResolver().delete(uri, null, null);
        }
    }

    private static final class CoverIdentity {
        final String title;
        final String author;
        final String language;
        final String workKey;
        final String genres;

        CoverIdentity(String title, String author, String language, String workKey, String genres) {
            this.title = title;
            this.author = author;
            this.language = language;
            this.workKey = workKey;
            this.genres = genres;
        }
    }

    private void recordFile(Uri uri, String name, String mime, CoverIdentity cover) {
        if (cover == null) {
            ShelfFiles.record(this, uri, name, mime);
        } else {
            ShelfFiles.record(this, uri, name, mime, cover.title, cover.author, cover.language);
            ReadingTaste.record(this, cover.workKey, cover.genres);
        }
    }

    private void pickDestination(File file, String name, Format format, String mime, CoverIdentity cover) {
        discardPending();
        pendingFile = file;
        pendingName = name;
        pendingFormat = format;
        pendingMime = mime;
        pendingCover = cover;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, SAVE_DOCUMENT);
        } catch (ActivityNotFoundException error) {
            discardPending();
            showStatus(text(R.string.main_android_could_not_find_an_app_to_save_files), true, null);
        }
    }

    private void savePending(Uri target, int flags) {
        File file = pendingFile;
        String name = pendingName;
        Format format = pendingFormat;
        if (file == null || format == null) return;
        String mime = pendingMime == null ? format.mime : pendingMime;
        boolean persistent;
        try {
            getContentResolver().takePersistableUriPermission(target, flags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
            persistent = (flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0;
        } catch (SecurityException ignored) {
            persistent = false;
        }
        boolean shelf = persistent;
        CoverIdentity cover = pendingCover;
        pendingFile = null;
        pendingName = null;
        pendingFormat = null;
        pendingMime = null;
        pendingCover = null;
        run(text(R.string.main_saving_book), task -> {
            boolean saved = false;
            try {
                try (OutputStream output = getContentResolver().openOutputStream(target, "w")) {
                    if (output == null) throw new IOException(text(R.string.main_could_not_open_the_file_for_writing));
                    try (InputStream input = new FileInputStream(file)) {
                        copy(input, output, Long.MAX_VALUE);
                    }
                }
                saved = true;
            } finally {
                file.delete();
                if (!saved) {
                    try {
                        android.provider.DocumentsContract.deleteDocument(getContentResolver(), target);
                    } catch (Exception error) {
                        Log.w("KnigoTorrent", "Could not remove incomplete destination.");
                    }
                }
            }
            String actual = SavedNames.read(getContentResolver(), target, name);
            if (shelf) recordFile(target, actual, mime, cover);
            task.success(text(R.string.main_saved) + actual, () -> showBook(target, mime));
        });
    }

    private void discardPending() {
        if (pendingFile != null) pendingFile.delete();
        pendingFile = null;
        pendingName = null;
        pendingFormat = null;
        pendingMime = null;
        pendingCover = null;
    }

    private void showBook(Uri uri, String mime) {
        lastBook = uri;
        lastMime = mime;
        fillStatusAction(text(R.string.main_open_214), this::openLastBook);
    }

    private void openLastBook() {
        if (lastBook != null) openFile(lastBook, lastMime);
    }

    private void openFile(Uri uri, String mime) {
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException error) {
            showStatus(text(R.string.main_android_could_not_open_this_file_check_that_a), true, null);
        }
    }

    private String documentName(Uri uri) {
        return SavedNames.read(getContentResolver(), uri, "Книга");
    }

    private void copyDocument(Uri from, File to, long maximum) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(from);
             OutputStream output = new FileOutputStream(to)) {
            if (input == null) throw new IOException(text(R.string.main_could_not_open_the_selected_file));
            copy(input, output, maximum);
        } catch (SecurityException denied) {
            throw new IOException(text(R.string.main_pick_file_again), denied);
        }
    }

    private static void copy(File from, OutputStream to) throws IOException {
        try (InputStream input = new FileInputStream(from)) {
            copy(input, to, BookTransfers.MAX_FB2_BYTES);
        }
    }

    private static void copy(InputStream input, OutputStream output, long maximum) throws IOException {
        byte[] buffer = new byte[128 * 1024];
        long total = 0;
        int transferred;
        while ((transferred = input.read(buffer)) != -1) {
            TorrentRanges.checkInterrupted();
            total += transferred;
            if (total > maximum) throw new IOException(text(R.string.main_the_file_exceeds_the_size_limit));
            output.write(buffer, 0, transferred);
        }
    }

    private interface Work {
        void run(Task task) throws Exception;
    }

    private void runIndexIntake(String initial, Work work) {
        run(initial, true, work);
    }

    private void run(String initial, Work work) {
        run(initial, false, work);
    }

    private void run(String initial, boolean indexIntake, Work work) {
        if (running != null || isDestroyed()) return;
        if (indexIntake) automaticIndex.beginIntake();
        cancelAnnotationTask();
        Task task = new Task(null);
        running = task;
        menu.setEnabled(false);
        addSourceButton.setEnabled(false);
        randomButton.setEnabled(false);
        ratingsButton.setEnabled(false);
        showStatus(initial, false, text(R.string.main_cancel));
        workers.operations.execute(() -> {
            task.enter();
            try {
                if (task.cancelled) throw new InterruptedIOException();
                work.run(task);
                post(() -> finish(task, task.message, false, task.after));
            } catch (Exception | LinkageError error) {
                if (task.cancelled || error instanceof InterruptedIOException) {
                    post(() -> finish(task, text(R.string.main_operation_canceled), false, null));
                } else {
                    String safe = safeMessage(error, text(R.string.main_could_not_complete_the_operation));
                    Log.e("KnigoTorrent", error.getClass().getSimpleName() + ": " + safe);
                    post(() -> finish(task, safe, true, null));
                }
            } finally {
                task.exit();
                if (indexIntake) automaticIndex.endIntake();
            }
        });
        if (indexIntake) IndexingService.requestNotifications(this);
    }

    private void finish(Task task, String text, boolean error, Runnable action) {
        if (running != task) return;
        running = null;
        menu.setEnabled(true);
        addSourceButton.setEnabled(true);
        randomButton.setEnabled(true);
        ratingsButton.setEnabled(true);
        scheduleListRatings();
        if (text == null) statusPanel.setVisibility(View.GONE);
        else showStatus(text, error, null);
        if (tab != TAB_CATALOG) updateTab();
        if (action != null) action.run();
        if (pendingAppearanceChange && pendingFile == null) recreate();
    }

    private void showStatus(String text, boolean error, String cancel) {
        statusLabel.setText(text);
        statusLabel.setTextColor(error ? appearance.error : appearance.ink);
        statusPanel.setVisibility(View.VISIBLE);
        progress.setVisibility(cancel == null ? View.GONE : View.VISIBLE);
        statusActions.removeAllViews();
        if (cancel != null) {
            fillStatusAction(cancel, () -> {
                if (running != null) {
                    running.cancel();
                    statusLabel.setText(text(R.string.main_canceling));
                    statusActions.removeAllViews();
                }
            });
        } else {
            fillStatusAction(text(R.string.main_close), () -> statusPanel.setVisibility(View.GONE));
        }
    }

    private void fillStatusAction(String text, Runnable action) {
        Button button = button(text, false);
        button.setOnClickListener(view -> action.run());
        statusActions.addView(button, new LinearLayout.LayoutParams(-2, dp(43)));
    }

    private void post(Runnable action) {
        main.post(() -> {
            if (!isDestroyed()) action.run();
        });
    }

    private static String safeMessage(Throwable error, String fallback) {
        String message = UiErrors.describe(error.getLocalizedMessage(), fallback);
        return message.replaceAll("(?i)(?:https?|udp)://\\S+", text(R.string.main_tracker_address));
    }

    private final class Task extends BookTransfers.Progress {
        private final Consumer<String> previewProgress;
        private CoverIdentity cover;
        private Thread thread;
        private Runnable timeout;
        private long nextTransferUpdate;
        private String downloadTitle;
        boolean importingRatings;
        String message = text(R.string.main_done);
        Runnable after;

        Task(Consumer<String> previewProgress) {
            this.previewProgress = previewProgress;
        }

        synchronized void enter() {
            thread = Thread.currentThread();
        }

        synchronized void exit() {
            thread = null;
            Thread.interrupted();
        }

        synchronized void cancel() {
            cancelled = true;
            if (timeout != null) main.removeCallbacks(timeout);
            if (thread != null) thread.interrupt();
        }

        @Override void transfer(String text) {
            if (previewProgress != null) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (now >= nextTransferUpdate) {
                nextTransferUpdate = now + 350;
                update(text);
            }
        }

        @Override void update(String text) {
            String status = downloadTitle == null ? text : downloadTitle + "\n" + text;
            post(() -> {
                if (cancelled) return;
                if (previewProgress != null) previewProgress.accept(text);
                else if (running == this) statusLabel.setText(status);
            });
        }

        void success(String text, Runnable action) {
            message = text;
            after = action;
        }
    }

    private static String filename(String title) {
        String cleaned = title.replaceAll("[\\x00-\\x1f\\\\/:*?\"<>|]", " ").trim()
                .replaceFirst("(?i)\\.fb2$", "").replaceAll("^\\.+|[. ]+$", "");
        if (cleaned.isEmpty()) return text(R.string.main_book_179);
        return cleaned.codePointCount(0, cleaned.length()) > 75
                ? cleaned.substring(0, cleaned.offsetByCodePoints(0, 75)) : cleaned;
    }

    private static String number(long value) {
        return NumberFormat.getIntegerInstance(UiLanguage.locale()).format(value);
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setTextColor(color);
        view.setTextSize(size);
        view.setText(text);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private ImageView icon(int resource, int tint) {
        ImageView image = new ImageView(this);
        image.setImageResource(resource);
        image.setColorFilter(tint);
        image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private ImageButton iconButton(int resource, String description, boolean filled) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(resource);
        button.setColorFilter(appearance.accent);
        button.setContentDescription(description);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(appearance.ripple),
                round(filled ? appearance.raised : Color.TRANSPARENT, 15, 0), round(Color.WHITE, 15, 0)));
        return button;
    }

    private EditText searchInput() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(text(R.string.main_title_author_or_series));
        input.setTextColor(appearance.ink);
        input.setHintTextColor(appearance.muted);
        input.setTextSize(16);
        input.setPadding(dp(5), dp(8), dp(6), dp(8));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setBackground(null);
        return input;
    }

    private LinearLayout searchBar(EditText input, ImageButton trailing) {
        LinearLayout bar = horizontal();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(52));
        bar.setPadding(dp(13), 0, dp(4), 0);
        bar.setBackground(round(appearance.card, 17, appearance.surfaceOutline));
        ImageView symbol = icon(R.drawable.ic_ui_search, appearance.accent);
        LinearLayout.LayoutParams symbolSize = new LinearLayout.LayoutParams(dp(20), dp(22));
        symbolSize.rightMargin = dp(7);
        bar.addView(symbol, symbolSize);
        bar.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(trailing, new LinearLayout.LayoutParams(dp(48), dp(48)));
        bar.setOnClickListener(view -> {
            input.requestFocus();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
        return bar;
    }

    private Button chip(String value, boolean selected) {
        Button option = button(value, false);
        option.setMinWidth(0);
        option.setMinimumWidth(0);
        option.setTextSize(13);
        option.setTextColor(selected ? appearance.accent : appearance.muted);
        option.setSelected(selected);
        option.setBackground(new RippleDrawable(ColorStateList.valueOf(appearance.ripple),
                round(selected ? appearance.soft : Color.TRANSPARENT, 13, appearance.surfaceOutline),
                round(Color.WHITE, 13, 0)));
        return option;
    }

    private void appendChip(LinearLayout row, Button option) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        option.setMinimumHeight(dp(48));
        option.setMinHeight(dp(48));
        if (row.getChildCount() > 0) size.leftMargin = dp(8);
        row.addView(option, size);
    }

    private HorizontalScrollView horizontalStrip(LinearLayout contents) {
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        strip.addView(contents, new HorizontalScrollView.LayoutParams(-2, -2));
        return strip;
    }

    private ImageView coverPlaceholder() {
        ImageView image = new ImageView(this);
        image.setBackground(round(appearance.raised, 5, appearance.surfaceOutline));
        image.setClipToOutline(true);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private Button button(String text, boolean filled) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTextColor(filled ? appearance.buttonInk : appearance.accent);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(filled ? appearance.buttonRipple : appearance.ripple),
                round(filled ? appearance.accent : Color.TRANSPARENT, 24, 0), round(Color.WHITE, 24, 0)));
        return view;
    }

    private GradientDrawable round(int fill, int radius, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        if (border != 0) drawable.setStroke(dp(1), border);
        return drawable;
    }

    private void addTop(LinearLayout layout, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        layout.addView(child, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class BookRow {
        final ImageView cover;
        final TextView title;
        final TextView detail;
        final TextView score;
        Inpx.Book shown;
        BookCovers.Request request;

        void cancel() {
            if (request != null) request.cancel();
            request = null;
            shown = null;
        }

        BookRow(ImageView cover, TextView title, TextView detail, TextView score) {
            this.cover = cover;
            this.title = title;
            this.detail = detail;
            this.score = score;
        }
    }

    private final class BookAdapter extends BaseAdapter {
        @Override public int getCount() { return books.size(); }
        @Override public Inpx.Book getItem(int position) { return books.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout wrapper;
            BookRow rowViews;
            if (convertView instanceof LinearLayout) {
                wrapper = (LinearLayout) convertView;
                rowViews = (BookRow) wrapper.getTag();
            } else {
                wrapper = horizontal();
                wrapper.setPadding(dp(1), dp(11), dp(1), dp(11));
                wrapper.setGravity(Gravity.CENTER_VERTICAL);
                ImageView cover = coverPlaceholder();
                LinearLayout.LayoutParams coverSpace = new LinearLayout.LayoutParams(dp(46), dp(66));
                coverSpace.rightMargin = dp(13);
                wrapper.addView(cover, coverSpace);
                LinearLayout body = vertical();
                wrapper.addView(body, new LinearLayout.LayoutParams(0, -2, 1));
                TextView title = label("", 17, appearance.ink, true);
                title.setMaxLines(3);
                body.addView(title);
                TextView detail = label("", 13, appearance.muted, false);
                detail.setMaxLines(2);
                addTop(body, detail, 3);
                TextView score = label("", 11, appearance.rating, true);
                score.setMinHeight(dp(44));
                score.setGravity(Gravity.CENTER_VERTICAL);
                // Keep titles at the same width when the first score arrives.
                score.setSingleLine();
                int width = (int) Math.ceil(score.getPaint().measureText("★ 9,99 / 10")) + dp(4);
                LinearLayout.LayoutParams scoreSpace = new LinearLayout.LayoutParams(width, -2);
                scoreSpace.leftMargin = dp(6);
                wrapper.addView(score, scoreSpace);
                rowViews = new BookRow(cover, title, detail, score);
                wrapper.setTag(rowViews);
            }
            Inpx.Book book = getItem(position);
            CatalogSearch.Hit hit = bookHits.get(book);
            CatalogDb.Rating rating = hit == null ? null : hit.rating;
            String displayTitle = hit == null ? book.title : hit.workTitle;
            rowViews.title.setText(displayTitle);
            if (rowViews.shown != book) {
                rowViews.cancel();
                rowViews.shown = book;
                rowViews.cover.setImageDrawable(new BookJacket(displayTitle, book.author));
                rowViews.request = catalogPreviews.load(hit == null ? null : hit.sourceKey, book, bitmap -> {
                    if (rowViews.shown == book && bitmap != null) rowViews.cover.setImageBitmap(bitmap);
                });
            }
            String authorSeries = BookMedia.audio(book) ? text(R.string.main_audio) : "";
            if (!book.author.isEmpty()) {
                if (!authorSeries.isEmpty()) authorSeries += " · ";
                authorSeries += book.author;
            }
            if (!book.series.isEmpty()) {
                if (!authorSeries.isEmpty()) authorSeries += " · ";
                authorSeries += BookCardDialog.cleanSeries(book.series);
                if (!book.seriesNumber.isEmpty()) authorSeries += " № " + book.seriesNumber;
            }
            if (!book.language.isEmpty()) {
                if (!authorSeries.isEmpty()) authorSeries += " · ";
                authorSeries += FilterLabels.language(book.language);
            }
            if (hit != null && hit.workIsCollection) {
                if (!authorSeries.isEmpty()) authorSeries += " · ";
                authorSeries += text(R.string.main_collection);
            }
            bindScore(rowViews.score, rating);
            rowViews.detail.setText(authorSeries);
            rowViews.detail.setVisibility(authorSeries.isEmpty() ? View.GONE : View.VISIBLE);
            return wrapper;
        }
    }

    enum Format {
        EPUB("epub", "application/epub+zip"),
        FB2("fb2", "application/x-fictionbook+xml"),
        TXT("txt", "text/plain"),
        ORIGINAL("", "application/octet-stream");

        final String extension;
        final String mime;
        Format(String extension, String mime) {
            this.extension = extension;
            this.mime = mime;
        }
    }
}
