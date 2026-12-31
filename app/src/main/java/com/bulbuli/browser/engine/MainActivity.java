package com.bulbuli.browser.engine;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebResponse;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * B Browser Nova — Nova engine browser on Mozilla GeckoView (the real
 * Firefox Gecko engine; no android.webkit.WebView anywhere).
 *
 * Each tab is its own GeckoSession; incognito tabs are private-mode
 * sessions and are never written to history or the saved session.
 * History/bookmarks/downloads/permissions/session live in BrowserStore.
 */
public class MainActivity extends Activity {

    private static final String HOME_URL = "https://search.bulbuli.workers.dev/";
    private static final String SEARCH_URL =
            "https://search.bulbuli.workers.dev/search?q=";

    private static final int REQ_ANDROID_PERMS = 1001;
    private static final int REQ_SITE_PERMS = 1002;
    private static final int REQ_FILE_PICKER = 1003;
    private static final int REQ_LEGACY_STORAGE = 1004;

    /** One browser tab = one GeckoSession. */
    private static final class Tab {
        final GeckoSession session;
        final boolean privateMode;
        String url = "";
        String title = "";
        String sessionState = "";
        boolean canGoBack;
        boolean canGoForward;
        boolean loading;
        int progress;
        boolean desktopMode;
        boolean secure;
        String securityHost = "";
        String certificateSubject = "";
        /** Incognito-only permission decisions, kept in memory for this tab. */
        final Map<String, Boolean> sessionPermissions = new HashMap<>();

        Tab(GeckoSession session, boolean privateMode) {
            this.session = session;
            this.privateMode = privateMode;
        }
    }

    private interface PermContinuation {
        void run(boolean granted);
    }

    private static GeckoRuntime runtime;

    private BrowserStore store;
    private final List<Tab> tabs = new ArrayList<>();
    private Tab currentTab;

    private LinearLayout topBar;
    private TextView backButton;
    private TextView forwardButton;
    private TextView homeButton;
    private ImageView lockButton;
    private EditText addressBar;
    private TextView reloadButton;
    private TextView tabCountButton;
    private TextView menuButton;
    private ProgressBar progressBar;
    private GeckoView geckoView;
    private boolean addressFocused;

    private LinearLayout findBar;
    private EditText findInput;
    private TextView findCount;

    private GeckoSession.PermissionDelegate.Callback pendingAndroidPermCallback;
    private PermContinuation pendingSitePermContinuation;
    private boolean pendingSitePermAnyOf;
    private GeckoSession.PromptDelegate.FilePrompt pendingFilePrompt;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> pendingFileResult;
    private WebResponse pendingLegacyDownload;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            startBrowser(savedInstanceState);
        } catch (Throwable t) {
            // Never close silently on launch: show the real error so it
            // can be reported and fixed (0.2.0 died before the UI with
            // a missing dependency class and showed nothing).
            TextView message = new TextView(this);
            message.setText("B Browser Nova could not start.\n\n"
                    + t.getClass().getSimpleName() + ": "
                    + String.valueOf(t.getMessage())
                    + "\n\nPlease send a screenshot of this screen.");
            message.setTextSize(16);
            message.setPadding(dp(24), dp(48), dp(24), dp(24));
            setContentView(message);
        }
    }

    private void startBrowser(Bundle savedInstanceState) {
        store = new BrowserStore(this);
        if (runtime == null) {
            runtime = GeckoRuntime.create(this);
            // Stronger than Chrome by default: strict enhanced tracking
            // protection (ads, analytics, social, cryptomining,
            // fingerprinting, email trackers), strict social tracking
            // protection and first-party cookie isolation.
            ContentBlocking.Settings blocking =
                    runtime.getSettings().getContentBlocking();
            blocking.setEnhancedTrackingProtectionLevel(
                    ContentBlocking.EtpLevel.STRICT);
            blocking.setAntiTracking(ContentBlocking.AntiTracking.STRICT);
            blocking.setStrictSocialTrackingProtection(true);
            blocking.setCookieBehavior(
                    ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS);
            blocking.setCookieBehaviorPrivateMode(
                    ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS);
        }
        buildUi();

        Intent intent = getIntent();
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            openTab(intent.getData().toString(), false, true);
        } else if (!restoreSavedTabs()) {
            openTab(HOME_URL, false, true);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            openTab(intent.getData().toString(), false, true);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        for (Tab tab : tabs) {
            if (!tab.privateMode) {
                try {
                    tab.session.flushSessionState();
                } catch (Exception ignored) {
                }
            }
        }
        saveSession();
    }

    // ------------------------------------------------------------------ UI

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView barButton(String glyph, String description) {
        TextView button = new TextView(this);
        button.setText(glyph);
        button.setContentDescription(description);
        button.setTextSize(20);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(Color.rgb(0x1c, 0x1c, 0x1e));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(48)));
        button.setBackgroundResource(android.R.drawable.list_selector_background);
        return button;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(2), dp(4), dp(2), dp(4));
        topBar.setBackgroundColor(Color.rgb(0xf7, 0xf7, 0xf8));

        backButton = barButton("←", "Back");
        forwardButton = barButton("→", "Forward");
        homeButton = barButton("⌂", "Home");

        lockButton = new ImageView(this);
        lockButton.setContentDescription("Site security");
        lockButton.setPadding(dp(6), dp(6), dp(2), dp(6));
        lockButton.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(48)));
        lockButton.setBackgroundResource(android.R.drawable.list_selector_background);
        lockButton.setOnClickListener(v -> showSecurityInfo());

        addressBar = new EditText(this);
        addressBar.setHint("Search or type web address");
        addressBar.setSingleLine(true);
        addressBar.setTextSize(15);
        addressBar.setTextColor(Color.rgb(0x1c, 0x1c, 0x1e));
        addressBar.setHintTextColor(Color.rgb(0x8a, 0x8a, 0x8e));
        addressBar.setPadding(dp(12), dp(8), dp(12), dp(8));
        addressBar.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setSelectAllOnFocus(true);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Color.rgb(0xe9, 0xe9, 0xec));
        pill.setCornerRadius(dp(22));
        addressBar.setBackground(pill);
        LinearLayout.LayoutParams addressParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        addressParams.setMargins(dp(2), 0, dp(2), 0);
        addressBar.setLayoutParams(addressParams);

        reloadButton = barButton("↻", "Reload");
        tabCountButton = barButton("1", "Tabs");
        tabCountButton.setTextSize(14);
        tabCountButton.setTypeface(Typeface.DEFAULT_BOLD);
        menuButton = barButton("⋮", "Menu");

        topBar.addView(backButton);
        topBar.addView(forwardButton);
        topBar.addView(homeButton);
        topBar.addView(lockButton);
        topBar.addView(addressBar);
        topBar.addView(reloadButton);
        topBar.addView(tabCountButton);
        topBar.addView(menuButton);
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        findBar = buildFindBar();
        findBar.setVisibility(View.GONE);
        root.addView(findBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        geckoView = new GeckoView(this);
        root.addView(geckoView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        backButton.setOnClickListener(v -> {
            if (currentTab != null && currentTab.canGoBack) {
                currentTab.session.goBack();
            }
        });
        forwardButton.setOnClickListener(v -> {
            if (currentTab != null && currentTab.canGoForward) {
                currentTab.session.goForward();
            }
        });
        homeButton.setOnClickListener(v -> {
            if (currentTab != null) {
                currentTab.session.loadUri(HOME_URL);
            }
        });
        reloadButton.setOnClickListener(v -> {
            if (currentTab == null) return;
            if (currentTab.loading) {
                currentTab.session.stop();
            } else {
                currentTab.session.reload();
            }
        });
        tabCountButton.setOnClickListener(v -> showTabSwitcher());
        menuButton.setOnClickListener(this::showMenu);

        addressBar.setOnFocusChangeListener((v, hasFocus) -> {
            addressFocused = hasFocus;
            if (!hasFocus) {
                refreshChrome();
            }
        });
        addressBar.setOnEditorActionListener((v, actionId, event) -> {
            boolean go = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && event.getAction() == KeyEvent.ACTION_DOWN);
            if (go) {
                navigateFromAddressBar();
                return true;
            }
            return false;
        });
    }

    private LinearLayout buildFindBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(4), dp(4));
        bar.setBackgroundColor(Color.rgb(0xf7, 0xf7, 0xf8));

        findInput = new EditText(this);
        findInput.setHint("Find in page");
        findInput.setSingleLine(true);
        findInput.setTextSize(15);
        findInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        bar.addView(findInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        findCount = new TextView(this);
        findCount.setTextSize(13);
        findCount.setTextColor(Color.rgb(0x66, 0x66, 0x6b));
        findCount.setPadding(dp(6), 0, dp(2), 0);
        bar.addView(findCount);

        TextView prev = barButton("↑", "Previous match");
        TextView next = barButton("↓", "Next match");
        TextView close = barButton("✕", "Close find");
        bar.addView(prev);
        bar.addView(next);
        bar.addView(close);

        findInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                runFind(true);
            }
        });
        findInput.setOnEditorActionListener((v, actionId, event) -> {
            runFind(true);
            return true;
        });
        prev.setOnClickListener(v -> runFind(false));
        next.setOnClickListener(v -> runFind(true));
        close.setOnClickListener(v -> closeFind());
        return bar;
    }

    private void openFind() {
        findBar.setVisibility(View.VISIBLE);
        findInput.requestFocus();
        InputMethodManager imm =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
        }
        if (!findInput.getText().toString().isEmpty()) {
            runFind(true);
        }
    }

    private void closeFind() {
        findBar.setVisibility(View.GONE);
        findCount.setText("");
        if (currentTab != null) {
            try {
                currentTab.session.getFinder().clear();
            } catch (Exception ignored) {
            }
        }
        geckoView.requestFocus();
    }

    private void runFind(boolean forward) {
        if (currentTab == null) return;
        String text = findInput.getText().toString();
        if (text.isEmpty()) {
            findCount.setText("");
            try {
                currentTab.session.getFinder().clear();
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            currentTab.session.getFinder().setDisplayFlags(
                    GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL);
            int flags = forward
                    ? GeckoSession.FINDER_FIND_FORWARD
                    : GeckoSession.FINDER_FIND_BACKWARDS;
            currentTab.session.getFinder().find(text, flags).accept(result -> {
                if (result == null || !result.found || result.total == 0) {
                    findCount.setText("0/0");
                } else {
                    findCount.setText(result.current + "/" + result.total);
                }
            }, error -> findCount.setText("0/0"));
        } catch (Exception e) {
            findCount.setText("0/0");
        }
    }

    /** Reflect the current tab's state in the top bar. */
    private void refreshChrome() {
        if (currentTab == null) return;
        boolean dark = currentTab.privateMode;
        topBar.setBackgroundColor(dark
                ? Color.rgb(0x24, 0x1f, 0x31) : Color.rgb(0xf7, 0xf7, 0xf8));
        int ink = dark ? Color.WHITE : Color.rgb(0x1c, 0x1c, 0x1e);
        backButton.setTextColor(ink);
        forwardButton.setTextColor(ink);
        homeButton.setTextColor(ink);
        reloadButton.setTextColor(ink);
        tabCountButton.setTextColor(ink);
        menuButton.setTextColor(ink);
        addressBar.setTextColor(ink);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(dark ? Color.rgb(0x3a, 0x33, 0x4d) : Color.rgb(0xe9, 0xe9, 0xec));
        pill.setCornerRadius(dp(22));
        addressBar.setBackground(pill);

        // HTTPS lock indicator.
        String url = currentTab.url == null ? "" : currentTab.url;
        if (url.startsWith("https://") && currentTab.secure) {
            lockButton.setImageResource(android.R.drawable.ic_lock_lock);
            lockButton.setColorFilter(Color.rgb(0x1e, 0x7d, 0x32));
            lockButton.setContentDescription("Secure connection (HTTPS)");
        } else if (url.startsWith("http://")) {
            lockButton.setImageResource(android.R.drawable.ic_dialog_alert);
            lockButton.setColorFilter(Color.rgb(0xc6, 0x28, 0x28));
            lockButton.setContentDescription("Not secure (HTTP)");
        } else {
            lockButton.setImageResource(android.R.drawable.ic_menu_info_details);
            lockButton.setColorFilter(ink);
            lockButton.setContentDescription("Site information");
        }

        backButton.setAlpha(currentTab.canGoBack ? 1f : 0.3f);
        forwardButton.setAlpha(currentTab.canGoForward ? 1f : 0.3f);
        reloadButton.setText(currentTab.loading ? "✕" : "↻");
        reloadButton.setContentDescription(currentTab.loading ? "Stop" : "Reload");
        tabCountButton.setText(String.valueOf(tabs.size()));
        if (!addressFocused) {
            if (!url.equals(addressBar.getText().toString())) {
                addressBar.setText(url);
            }
        }
        if (currentTab.loading && currentTab.progress < 100) {
            progressBar.setVisibility(View.VISIBLE);
            progressBar.setProgress(Math.max(5, currentTab.progress));
        } else {
            progressBar.setVisibility(View.GONE);
        }
        String title = currentTab.title == null || currentTab.title.isEmpty()
                ? "B Browser Nova" : currentTab.title;
        setTitle(currentTab.privateMode ? title + " (Incognito)" : title);
    }

    private void showSecurityInfo() {
        if (currentTab == null) return;
        String url = currentTab.url == null ? "" : currentTab.url;
        String host = hostOf(url);
        StringBuilder message = new StringBuilder();
        if (url.startsWith("https://") && currentTab.secure) {
            message.append("Connection is secure (HTTPS).\n");
            message.append("Your data sent to ").append(host)
                    .append(" is encrypted.");
            if (!currentTab.certificateSubject.isEmpty()) {
                message.append("\n\nCertificate: ")
                        .append(currentTab.certificateSubject);
            }
        } else if (url.startsWith("http://")) {
            message.append("Connection is NOT secure (HTTP).\n");
            message.append("Data sent to ").append(host)
                    .append(" can be seen by others. Do not enter passwords "
                            + "or payment details here.");
        } else {
            message.append(url.isEmpty() ? "No page loaded." : url);
        }
        new AlertDialog.Builder(this)
                .setTitle(host.isEmpty() ? "Site information" : host)
                .setMessage(message.toString())
                .setPositiveButton("OK", null)
                .show();
    }

    static String hostOf(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    static String originOf(String url) {
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return url == null ? "" : url;
            String origin = scheme + "://" + host;
            if (uri.getPort() > 0) origin += ":" + uri.getPort();
            return origin;
        } catch (Exception e) {
            return url == null ? "" : url;
        }
    }

    // ------------------------------------------------------------ navigation

    private void navigateFromAddressBar() {
        if (currentTab == null) return;
        String input = addressBar.getText().toString().trim();
        if (input.isEmpty()) return;
        currentTab.session.loadUri(resolveInput(input));
        addressBar.clearFocus();
        InputMethodManager imm =
                (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(addressBar.getWindowToken(), 0);
        }
        geckoView.requestFocus();
    }

    /**
     * Address-bar text -> URL. Anything that does not look like a host
     * (spaces, or no dot) goes to Bulbuli Search.
     */
    static String resolveInput(String input) {
        String text = input.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("about:") || lower.startsWith("data:")) {
            return text;
        }
        boolean looksLikeHost = !text.contains(" ")
                && (text.contains(".") || lower.startsWith("localhost")
                        || text.contains(":"));
        if (looksLikeHost) {
            boolean local = lower.startsWith("localhost")
                    || lower.matches("^\\d{1,3}(\\.\\d{1,3}){3}([:/].*)?$");
            return (local ? "http://" : "https://") + text;
        }
        try {
            return SEARCH_URL + URLEncoder.encode(text, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return SEARCH_URL + text;
        }
    }

    private void openInCurrentTab(String url) {
        if (currentTab == null) {
            openTab(url, false, true);
        } else {
            currentTab.session.loadUri(url);
        }
    }

    // ------------------------------------------------------------------ tabs

    private Tab createTab(boolean privateMode) {
        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
                .usePrivateMode(privateMode)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build();
        GeckoSession session = new GeckoSession(settings);
        Tab tab = new Tab(session, privateMode);
        session.setNavigationDelegate(new NavigationDelegate(tab));
        session.setProgressDelegate(new ProgressDelegate(tab));
        session.setContentDelegate(new ContentDelegate(tab));
        session.setPromptDelegate(new PromptDelegate(tab));
        session.setPermissionDelegate(new PermissionDelegate(tab));
        session.setHistoryDelegate(new HistoryDelegate(tab));
        session.open(runtime);
        tabs.add(tab);
        return tab;
    }

    private Tab openTab(String url, boolean privateMode, boolean switchToIt) {
        Tab tab = createTab(privateMode);
        if (url != null && !url.isEmpty()) {
            tab.url = url;
            tab.session.loadUri(url);
        }
        if (switchToIt) {
            switchToTab(tab);
        } else {
            refreshChrome();
        }
        saveSession();
        return tab;
    }

    private void switchToTab(Tab tab) {
        if (currentTab != null && currentTab != tab
                && findBar.getVisibility() == View.VISIBLE) {
            closeFind();
        }
        currentTab = tab;
        geckoView.setSession(tab.session);
        addressBar.clearFocus();
        refreshChrome();
        saveSession();
    }

    private void closeTab(Tab tab) {
        int index = tabs.indexOf(tab);
        if (index < 0) return;
        tabs.remove(tab);
        try {
            tab.session.close();
        } catch (Exception ignored) {
            // Session already gone; closing the tab must not crash the app.
        }
        if (tabs.isEmpty()) {
            openTab(HOME_URL, false, true);
            return;
        }
        if (currentTab == tab) {
            switchToTab(tabs.get(Math.min(index, tabs.size() - 1)));
        } else {
            refreshChrome();
            saveSession();
        }
    }

    /** Save non-incognito tabs so they come back after the app closes. */
    private void saveSession() {
        if (store == null) return;
        List<BrowserStore.SavedTab> saved = new ArrayList<>();
        int current = 0;
        for (Tab tab : tabs) {
            if (tab.privateMode) continue;
            if (tab.url == null || tab.url.isEmpty()) continue;
            if (tab == currentTab) current = saved.size();
            BrowserStore.SavedTab st = new BrowserStore.SavedTab();
            st.url = tab.url;
            st.title = tab.title;
            st.state = tab.sessionState;
            st.desktop = tab.desktopMode;
            saved.add(st);
        }
        store.saveSession(saved, current);
    }

    private boolean restoreSavedTabs() {
        if (store.savedTabs.isEmpty()) return false;
        List<Tab> restored = new ArrayList<>();
        for (BrowserStore.SavedTab st : new ArrayList<>(store.savedTabs)) {
            Tab tab = createTab(false);
            tab.url = st.url;
            tab.title = st.title;
            tab.desktopMode = st.desktop;
            if (st.desktop) {
                applyDesktopMode(tab, false);
            }
            boolean restoredState = false;
            if (st.state != null && !st.state.isEmpty()) {
                try {
                    tab.session.restoreState(
                            GeckoSession.SessionState.fromString(st.state));
                    restoredState = true;
                } catch (Exception ignored) {
                    restoredState = false;
                }
            }
            if (!restoredState) {
                tab.session.loadUri(st.url);
            }
            restored.add(tab);
        }
        if (restored.isEmpty()) return false;
        int index = Math.max(0, Math.min(store.savedCurrentTab, restored.size() - 1));
        switchToTab(restored.get(index));
        return true;
    }

    private void showTabSwitcher() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        scroll.addView(list);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Tabs (" + tabs.size() + ")")
                .setView(scroll)
                .setPositiveButton("New tab", (d, w) -> openTab(HOME_URL, false, true))
                .setNeutralButton("New incognito tab",
                        (d, w) -> openTab(HOME_URL, true, true))
                .setNegativeButton("Close", null)
                .create();

        for (Tab tab : new ArrayList<>(tabs)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(6), dp(10));
            if (tab == currentTab) {
                row.setBackgroundColor(Color.rgb(0xe8, 0xf0, 0xfe));
            }

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            String titleText = tab.title == null || tab.title.isEmpty()
                    ? (tab.url == null || tab.url.isEmpty() ? "New tab" : tab.url)
                    : tab.title;
            title.setText((tab.privateMode ? "Incognito · " : "") + titleText);
            title.setTextSize(15);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            TextView url = new TextView(this);
            url.setText(tab.url == null ? "" : tab.url);
            url.setTextSize(12);
            url.setTextColor(Color.rgb(0x66, 0x66, 0x6b));
            url.setMaxLines(1);
            url.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);
            texts.addView(url);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView close = new TextView(this);
            close.setText("✕");
            close.setContentDescription("Close tab");
            close.setTextSize(18);
            close.setGravity(Gravity.CENTER);
            close.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
            close.setOnClickListener(v -> {
                dialog.dismiss();
                closeTab(tab);
            });
            row.addView(close);

            row.setOnClickListener(v -> {
                dialog.dismiss();
                switchToTab(tab);
            });
            list.addView(row);
        }
        dialog.show();
    }

    // ------------------------------------------------------------------ menu

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "New tab");
        menu.getMenu().add(0, 2, 1, "New incognito tab");
        boolean bookmarked = currentTab != null && store.isBookmarked(currentTab.url);
        menu.getMenu().add(0, 3, 2,
                bookmarked ? "Remove bookmark" : "Bookmark this page");
        menu.getMenu().add(0, 4, 3, "Bookmarks");
        menu.getMenu().add(0, 5, 4, "History");
        menu.getMenu().add(0, 6, 5, "Downloads");
        menu.getMenu().add(0, 7, 6, "Find in page");
        android.view.MenuItem desktop = menu.getMenu().add(0, 8, 7, "Desktop site");
        desktop.setCheckable(true);
        desktop.setChecked(currentTab != null && currentTab.desktopMode);
        menu.getMenu().add(0, 9, 8, "Clear browsing data");
        menu.getMenu().add(0, 10, 9, "Close tab");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    openTab(HOME_URL, false, true);
                    return true;
                case 2:
                    openTab(HOME_URL, true, true);
                    return true;
                case 3:
                    toggleBookmark();
                    return true;
                case 4:
                    showBookmarks();
                    return true;
                case 5:
                    showHistory();
                    return true;
                case 6:
                    showDownloads();
                    return true;
                case 7:
                    openFind();
                    return true;
                case 8:
                    toggleDesktopMode();
                    return true;
                case 9:
                    showClearData();
                    return true;
                case 10:
                    if (currentTab != null) closeTab(currentTab);
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    private void toggleBookmark() {
        if (currentTab == null || currentTab.url == null
                || currentTab.url.isEmpty()) {
            Toast.makeText(this, "No page to bookmark", Toast.LENGTH_SHORT).show();
            return;
        }
        if (store.isBookmarked(currentTab.url)) {
            store.removeBookmark(currentTab.url);
            Toast.makeText(this, "Bookmark removed", Toast.LENGTH_SHORT).show();
        } else {
            store.addBookmark(currentTab.url, currentTab.title);
            Toast.makeText(this, "Bookmarked", Toast.LENGTH_SHORT).show();
        }
    }

    /** Desktop site: desktop user-agent + desktop viewport, then reload. */
    private void toggleDesktopMode() {
        if (currentTab == null) return;
        currentTab.desktopMode = !currentTab.desktopMode;
        applyDesktopMode(currentTab, true);
        saveSession();
        Toast.makeText(this,
                currentTab.desktopMode ? "Desktop site on" : "Desktop site off",
                Toast.LENGTH_SHORT).show();
    }

    private void applyDesktopMode(Tab tab, boolean reload) {
        GeckoSessionSettings settings = tab.session.getSettings();
        settings.setUserAgentMode(tab.desktopMode
                ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        settings.setViewportMode(tab.desktopMode
                ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
        if (reload) {
            tab.session.reload();
        }
    }

    // ------------------------------------------------------- list dialogs

    private interface RowAction {
        void run();
    }

    /** Generic title/subtitle list dialog with per-row delete. */
    private void showEntryList(String dialogTitle,
            List<String[]> rows, List<RowAction> openActions,
            List<RowAction> deleteActions, String emptyText,
            String extraButtonLabel, RowAction extraButtonAction) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));
        scroll.addView(list);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(dialogTitle)
                .setView(scroll)
                .setNegativeButton("Close", null);
        if (extraButtonLabel != null) {
            builder.setPositiveButton(extraButtonLabel,
                    (d, w) -> extraButtonAction.run());
        }
        AlertDialog dialog = builder.create();

        if (rows.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(emptyText);
            empty.setTextSize(15);
            empty.setPadding(dp(12), dp(16), dp(12), dp(16));
            list.addView(empty);
        }
        for (int i = 0; i < rows.size(); i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(6), dp(10));

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(rows.get(i)[0]);
            title.setTextSize(15);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            TextView sub = new TextView(this);
            sub.setText(rows.get(i)[1]);
            sub.setTextSize(12);
            sub.setTextColor(Color.rgb(0x66, 0x66, 0x6b));
            sub.setMaxLines(1);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(title);
            texts.addView(sub);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (deleteActions != null) {
                TextView delete = new TextView(this);
                delete.setText("✕");
                delete.setContentDescription("Delete");
                delete.setTextSize(18);
                delete.setGravity(Gravity.CENTER);
                delete.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
                delete.setOnClickListener(v -> {
                    dialog.dismiss();
                    deleteActions.get(index).run();
                });
                row.addView(delete);
            }
            row.setOnClickListener(v -> {
                dialog.dismiss();
                openActions.get(index).run();
            });
            list.addView(row);
        }
        dialog.show();
    }

    private void showHistory() {
        List<BrowserStore.Entry> entries = new ArrayList<>(store.history);
        List<String[]> rows = new ArrayList<>();
        List<RowAction> open = new ArrayList<>();
        List<RowAction> delete = new ArrayList<>();
        DateFormat format = DateFormat.getDateTimeInstance(
                DateFormat.SHORT, DateFormat.SHORT);
        for (BrowserStore.Entry e : entries) {
            String title = e.title == null || e.title.isEmpty() ? e.url : e.title;
            rows.add(new String[]{title,
                    e.url + " · " + format.format(new Date(e.time))});
            open.add(() -> openInCurrentTab(e.url));
            delete.add(() -> {
                store.history.remove(e);
                store.save();
                showHistory();
            });
        }
        showEntryList("History", rows, open, delete,
                "No history yet. Pages you visit will appear here.",
                entries.isEmpty() ? null : "Clear all",
                () -> {
                    store.history.clear();
                    store.save();
                    Toast.makeText(this, "History cleared",
                            Toast.LENGTH_SHORT).show();
                });
    }

    private void showBookmarks() {
        List<BrowserStore.Entry> entries = new ArrayList<>(store.bookmarks);
        List<String[]> rows = new ArrayList<>();
        List<RowAction> open = new ArrayList<>();
        List<RowAction> delete = new ArrayList<>();
        for (BrowserStore.Entry e : entries) {
            String title = e.title == null || e.title.isEmpty() ? e.url : e.title;
            rows.add(new String[]{title, e.url});
            open.add(() -> openInCurrentTab(e.url));
            delete.add(() -> {
                store.removeBookmark(e.url);
                showBookmarks();
            });
        }
        showEntryList("Bookmarks", rows, open, delete,
                "No bookmarks yet. Use the menu to bookmark a page.",
                null, null);
    }

    private void showDownloads() {
        List<BrowserStore.Download> entries = new ArrayList<>(store.downloads);
        List<String[]> rows = new ArrayList<>();
        List<RowAction> open = new ArrayList<>();
        List<RowAction> delete = new ArrayList<>();
        for (BrowserStore.Download d : entries) {
            String sub;
            if ("downloading".equals(d.status)) {
                sub = "Downloading…";
            } else if ("failed".equals(d.status)) {
                sub = "Download failed · " + hostOf(d.sourceUrl);
            } else {
                sub = humanSize(d.size) + " · " + hostOf(d.sourceUrl);
            }
            rows.add(new String[]{d.name, sub});
            open.add(() -> openDownload(d));
            delete.add(() -> {
                deleteDownloadFile(d);
                store.removeDownload(d);
                showDownloads();
            });
        }
        showEntryList("Downloads", rows, open, delete,
                "No downloads yet. Downloaded files are saved in the "
                        + "phone's Downloads folder.",
                null, null);
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private void openDownload(BrowserStore.Download d) {
        if (!"done".equals(d.status) || d.uri == null || d.uri.isEmpty()) {
            Toast.makeText(this,
                    "downloading".equals(d.status)
                            ? "Still downloading" : "This download failed",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(d.uri),
                    d.mime == null || d.mime.isEmpty() ? "*/*" : d.mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "No app can open this file",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void deleteDownloadFile(BrowserStore.Download d) {
        try {
            if (d.uri != null && d.uri.startsWith("content://")) {
                getContentResolver().delete(Uri.parse(d.uri), null, null);
            }
        } catch (Exception ignored) {
            // Entry is removed either way.
        }
    }

    // ------------------------------------------------------ clear data

    private void showClearData() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        CheckBox historyBox = new CheckBox(this);
        historyBox.setText("Browsing history");
        historyBox.setChecked(true);
        CheckBox cookiesBox = new CheckBox(this);
        cookiesBox.setText("Cookies and site data (signs you out of sites)");
        cookiesBox.setChecked(true);
        CheckBox cacheBox = new CheckBox(this);
        cacheBox.setText("Cached images and files");
        cacheBox.setChecked(true);
        CheckBox permissionsBox = new CheckBox(this);
        permissionsBox.setText("Site permission decisions");
        permissionsBox.setChecked(false);
        box.addView(historyBox);
        box.addView(cookiesBox);
        box.addView(cacheBox);
        box.addView(permissionsBox);

        new AlertDialog.Builder(this)
                .setTitle("Clear browsing data")
                .setView(box)
                .setPositiveButton("Clear", (dialog, which) -> {
                    long flags = 0;
                    if (historyBox.isChecked()) {
                        store.history.clear();
                        store.save();
                        for (Tab tab : tabs) {
                            try {
                                tab.session.purgeHistory();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    if (cookiesBox.isChecked()) {
                        flags |= StorageController.ClearFlags.COOKIES
                                | StorageController.ClearFlags.DOM_STORAGES
                                | StorageController.ClearFlags.AUTH_SESSIONS;
                    }
                    if (cacheBox.isChecked()) {
                        flags |= StorageController.ClearFlags.ALL_CACHES;
                    }
                    if (permissionsBox.isChecked()) {
                        flags |= StorageController.ClearFlags.PERMISSIONS;
                        store.clearPermissions();
                        for (Tab tab : tabs) {
                            tab.sessionPermissions.clear();
                        }
                    }
                    if (flags != 0) {
                        runtime.getStorageController().clearData(flags);
                    }
                    Toast.makeText(this, "Browsing data cleared",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
            return;
        }
        // Page-by-page back inside the current tab first.
        if (currentTab != null && currentTab.canGoBack) {
            currentTab.session.goBack();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------- downloads

    /** Gecko hands us the response body; save the real file to Downloads. */
    private void startDownload(WebResponse response) {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
            pendingLegacyDownload = response;
            requestPermissions(
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQ_LEGACY_STORAGE);
            return;
        }
        String name = downloadFileName(response);
        String mime = headerValue(response, "content-type");
        if (mime != null && mime.contains(";")) {
            mime = mime.substring(0, mime.indexOf(';')).trim();
        }
        BrowserStore.Download entry = new BrowserStore.Download();
        entry.name = name;
        entry.mime = mime == null ? "" : mime;
        entry.sourceUrl = response.uri == null ? "" : response.uri;
        entry.time = System.currentTimeMillis();
        entry.status = "downloading";
        store.addDownload(entry);
        Toast.makeText(this, "Downloading " + name, Toast.LENGTH_SHORT).show();

        final String finalMime = entry.mime;
        new Thread(() -> {
            long written = 0;
            Uri savedUri = null;
            boolean ok = false;
            try {
                if (response.body == null) {
                    throw new IllegalStateException("empty body");
                }
                OutputStream out;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    if (!finalMime.isEmpty()) {
                        values.put(MediaStore.Downloads.MIME_TYPE, finalMime);
                    }
                    values.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS);
                    values.put(MediaStore.Downloads.IS_PENDING, 1);
                    savedUri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (savedUri == null) {
                        throw new IllegalStateException("MediaStore insert failed");
                    }
                    out = getContentResolver().openOutputStream(savedUri);
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File target = uniqueFile(dir, name);
                    out = new FileOutputStream(target);
                    savedUri = FileProvider.getUriForFile(this,
                            getPackageName() + ".fileprovider", target);
                }
                if (out == null) throw new IllegalStateException("no output");
                try (InputStream in = response.body; OutputStream o = out) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        o.write(buffer, 0, read);
                        written += read;
                    }
                }
                if (Build.VERSION.SDK_INT >= 29 && savedUri != null) {
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Downloads.IS_PENDING, 0);
                    getContentResolver().update(savedUri, done, null, null);
                }
                ok = true;
            } catch (Exception e) {
                ok = false;
                if (savedUri != null
                        && savedUri.toString().startsWith("content://media")) {
                    try {
                        getContentResolver().delete(savedUri, null, null);
                    } catch (Exception ignored) {
                    }
                }
            }
            entry.size = written;
            entry.uri = savedUri == null ? "" : savedUri.toString();
            entry.status = ok ? "done" : "failed";
            store.updateDownload(entry);
            final boolean success = ok;
            runOnUiThread(() -> Toast.makeText(this,
                    success ? "Downloaded " + name : "Download failed: " + name,
                    Toast.LENGTH_LONG).show());
        }, "bulbuli-download").start();
    }

    private File uniqueFile(File dir, String name) {
        File target = new File(dir, name);
        if (!target.exists()) return target;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            target = new File(dir, base + " (" + i + ")" + ext);
            if (!target.exists()) return target;
        }
        return target;
    }

    private String headerValue(WebResponse response, String name) {
        if (response.headers == null) return null;
        for (Map.Entry<String, String> e : response.headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    private String downloadFileName(WebResponse response) {
        String disposition = headerValue(response, "content-disposition");
        String name = null;
        if (disposition != null) {
            String lower = disposition.toLowerCase(Locale.ROOT);
            int star = lower.indexOf("filename*=");
            if (star >= 0) {
                String rest = disposition.substring(star + 10).trim();
                int semi = rest.indexOf(';');
                if (semi >= 0) rest = rest.substring(0, semi);
                rest = rest.replaceAll("^UTF-8''", "").replace("\"", "");
                try {
                    name = URLDecoder.decode(rest, "UTF-8");
                } catch (Exception ignored) {
                    name = rest;
                }
            } else {
                int idx = lower.indexOf("filename=");
                if (idx >= 0) {
                    String rest = disposition.substring(idx + 9).trim();
                    int semi = rest.indexOf(';');
                    if (semi >= 0) rest = rest.substring(0, semi);
                    name = rest.replace("\"", "").trim();
                }
            }
        }
        if (name == null || name.isEmpty()) {
            try {
                String segment = Uri.parse(response.uri).getLastPathSegment();
                if (segment != null && !segment.isEmpty()) {
                    name = segment;
                }
            } catch (Exception ignored) {
            }
        }
        if (name == null || name.isEmpty()) {
            name = "download";
            String mime = headerValue(response, "content-type");
            if (mime != null) {
                String ext = MimeTypeMap.getSingleton()
                        .getExtensionFromMimeType(mime.split(";")[0].trim());
                if (ext != null) name += "." + ext;
            }
        }
        // Never let a server choose a path.
        name = name.replaceAll("[/\\\\:*?\"<>|]", "_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "download";
        }
        return name;
    }

    // ----------------------------------------------------------- permissions

    /** Run continuation(true) once all Android permissions are granted. */
    private void ensureAndroidPermissions(String[] permissions,
            PermContinuation continuation) {
        ensureAndroidPermissions(permissions, continuation, false);
    }

    private void ensureAndroidPermissions(String[] permissions,
            PermContinuation continuation, boolean anyOf) {
        List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (checkSelfPermission(permission)
                    != PackageManager.PERMISSION_GRANTED) {
                missing.add(permission);
            }
        }
        if (missing.isEmpty() || (anyOf && missing.size() < permissions.length)) {
            continuation.run(true);
            return;
        }
        pendingSitePermContinuation = continuation;
        pendingSitePermAnyOf = anyOf;
        requestPermissions(missing.toArray(new String[0]), REQ_SITE_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean allGranted = grantResults.length > 0;
        for (int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) {
                allGranted = false;
            }
        }
        if (requestCode == REQ_ANDROID_PERMS
                && pendingAndroidPermCallback != null) {
            if (allGranted) {
                pendingAndroidPermCallback.grant();
            } else {
                pendingAndroidPermCallback.reject();
            }
            pendingAndroidPermCallback = null;
        } else if (requestCode == REQ_SITE_PERMS
                && pendingSitePermContinuation != null) {
            PermContinuation continuation = pendingSitePermContinuation;
            boolean anyOf = pendingSitePermAnyOf;
            pendingSitePermContinuation = null;
            pendingSitePermAnyOf = false;
            boolean anyGranted = false;
            for (int result : grantResults) {
                if (result == PackageManager.PERMISSION_GRANTED) anyGranted = true;
            }
            continuation.run(anyOf ? anyGranted : allGranted);
        } else if (requestCode == REQ_LEGACY_STORAGE
                && pendingLegacyDownload != null) {
            WebResponse response = pendingLegacyDownload;
            pendingLegacyDownload = null;
            if (allGranted) {
                startDownload(response);
            } else {
                Toast.makeText(this,
                        "Storage permission is needed to save downloads",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE_PICKER || pendingFilePrompt == null) {
            return;
        }
        GeckoSession.PromptDelegate.FilePrompt prompt = pendingFilePrompt;
        GeckoResult<GeckoSession.PromptDelegate.PromptResponse> result =
                pendingFileResult;
        pendingFilePrompt = null;
        pendingFileResult = null;
        if (resultCode != RESULT_OK || data == null) {
            result.complete(prompt.dismiss());
            return;
        }
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            result.complete(prompt.dismiss());
        } else if (uris.size() == 1) {
            result.complete(prompt.confirm(this, uris.get(0)));
        } else {
            result.complete(prompt.confirm(this, uris.toArray(new Uri[0])));
        }
    }

    /** Stored decision lookup; incognito decisions live only in the tab. */
    private Boolean storedDecision(Tab tab, String key) {
        if (tab.privateMode) {
            return tab.sessionPermissions.get(key);
        }
        return store.permissionDecision(key);
    }

    private void rememberDecision(Tab tab, String key, boolean allow) {
        if (tab.privateMode) {
            // Incognito: remembered for this tab only, never saved to disk.
            tab.sessionPermissions.put(key, allow);
        } else {
            store.setPermissionDecision(key, allow);
        }
    }

    // ------------------------------------------------------------- delegates

    private final class NavigationDelegate implements GeckoSession.NavigationDelegate {
        private final Tab tab;

        NavigationDelegate(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onLocationChange(GeckoSession session, String url,
                List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                Boolean hasUserGesture) {
            if (url != null) {
                boolean changed = !url.equals(tab.url);
                tab.url = url;
                if (changed) {
                    tab.secure = url.startsWith("https://");
                }
                if (!tab.privateMode) {
                    store.recordHistory(url, tab.title);
                    saveSession();
                }
            }
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onCanGoBack(GeckoSession session, boolean canGoBack) {
            tab.canGoBack = canGoBack;
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onCanGoForward(GeckoSession session, boolean canGoForward) {
            tab.canGoForward = canGoForward;
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public GeckoResult<AllowOrDeny> onLoadRequest(
                GeckoSession session, LoadRequest request) {
            String uri = request.uri == null ? "" : request.uri;
            String lower = uri.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http://") || lower.startsWith("https://")
                    || lower.startsWith("about:") || lower.startsWith("data:")
                    || lower.startsWith("blob:") || lower.startsWith("javascript:")) {
                return null; // allow Gecko to load it
            }
            // tel:, mailto:, intent:, market: etc. go to the owning app.
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {
                Toast.makeText(MainActivity.this,
                        "No app can open this link", Toast.LENGTH_SHORT).show();
            }
            return GeckoResult.fromValue(AllowOrDeny.DENY);
        }

        @Override
        public GeckoResult<GeckoSession> onNewSession(
                GeckoSession session, String uri) {
            // target=_blank / window.open -> a real new tab, same privacy mode.
            Tab newTab = openTab(uri, tab.privateMode, true);
            return GeckoResult.fromValue(newTab.session);
        }
    }

    private final class ProgressDelegate implements GeckoSession.ProgressDelegate {
        private final Tab tab;

        ProgressDelegate(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onPageStart(GeckoSession session, String url) {
            tab.loading = true;
            tab.progress = 0;
            if (url != null) tab.url = url;
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onPageStop(GeckoSession session, boolean success) {
            tab.loading = false;
            tab.progress = 100;
            if (!tab.privateMode) {
                store.recordHistory(tab.url, tab.title);
                saveSession();
            }
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onProgressChange(GeckoSession session, int progress) {
            tab.progress = progress;
            tab.loading = progress < 100;
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onSecurityChange(GeckoSession session,
                SecurityInformation securityInfo) {
            tab.secure = securityInfo != null && securityInfo.isSecure;
            tab.securityHost = securityInfo == null || securityInfo.host == null
                    ? "" : securityInfo.host;
            tab.certificateSubject = securityInfo == null
                    || securityInfo.certificate == null
                    ? "" : securityInfo.certificate.getSubjectX500Principal()
                            .getName();
            if (tab == currentTab) refreshChrome();
        }
    }

    private final class ContentDelegate implements GeckoSession.ContentDelegate {
        private final Tab tab;

        ContentDelegate(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onTitleChange(GeckoSession session, String title) {
            tab.title = title == null ? "" : title;
            if (!tab.privateMode) {
                store.updateHistoryTitle(tab.url, tab.title);
                saveSession();
            }
            if (tab == currentTab) refreshChrome();
        }

        @Override
        public void onExternalResponse(GeckoSession session, WebResponse response) {
            // Download: Gecko gives us the body, we save the real file.
            startDownload(response);
        }

        @Override
        public void onCrash(GeckoSession session) {
            recover(tab, "Page crashed, reloading");
        }

        @Override
        public void onKill(GeckoSession session) {
            recover(tab, "Page was closed by the system, reloading");
        }

        private void recover(Tab crashed, String message) {
            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            try {
                if (!crashed.session.isOpen()) {
                    crashed.session.open(runtime);
                }
                if (crashed == currentTab) {
                    geckoView.setSession(crashed.session);
                }
                if (crashed.url != null && !crashed.url.isEmpty()) {
                    crashed.session.loadUri(crashed.url);
                }
            } catch (Exception ignored) {
                // Nothing more we can do for this tab.
            }
        }
    }

    private final class HistoryDelegate implements GeckoSession.HistoryDelegate {
        private final Tab tab;

        HistoryDelegate(Tab tab) {
            this.tab = tab;
        }

        @Override
        public GeckoResult<Boolean> onVisited(GeckoSession session, String url,
                String lastVisitedURL, int flags) {
            if (!tab.privateMode) {
                store.recordHistory(url, tab.title);
            }
            return GeckoResult.fromValue(!tab.privateMode);
        }

        @Override
        public GeckoResult<boolean[]> getVisited(GeckoSession session, String[] urls) {
            boolean[] visited = new boolean[urls.length];
            if (!tab.privateMode) {
                for (int i = 0; i < urls.length; i++) {
                    visited[i] = store.hasVisited(urls[i]);
                }
            }
            return GeckoResult.fromValue(visited);
        }

        @Override
        public void onHistoryStateChange(GeckoSession session,
                HistoryList historyList) {
            if (!tab.privateMode
                    && historyList instanceof GeckoSession.SessionState) {
                tab.sessionState = historyList.toString();
                saveSession();
            }
        }
    }

    /** JavaScript alert/confirm/prompt, file upload, auth and choice prompts. */
    private final class PromptDelegate implements GeckoSession.PromptDelegate {
        private final Tab tab;

        PromptDelegate(Tab tab) {
            this.tab = tab;
        }

        private String promptTitle(String title) {
            if (title != null && !title.isEmpty()) return title;
            String host = hostOf(tab.url);
            return host.isEmpty() ? "B Browser Nova" : host;
        }

        @Override
        public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession session,
                AlertPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage(prompt.message)
                    .setPositiveButton("OK",
                            (d, w) -> result.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession session,
                ButtonPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage(prompt.message)
                    .setPositiveButton("OK", (d, w) -> result.complete(
                            prompt.confirm(ButtonPrompt.Type.POSITIVE)))
                    .setNegativeButton("Cancel",
                            (d, w) -> result.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onTextPrompt(GeckoSession session,
                TextPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            EditText input = new EditText(MainActivity.this);
            input.setText(prompt.defaultValue == null ? "" : prompt.defaultValue);
            input.setSingleLine(false);
            int pad = dp(20);
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setPadding(pad, dp(4), pad, 0);
            box.addView(input, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage(prompt.message)
                    .setView(box)
                    .setPositiveButton("OK", (d, w) -> result.complete(
                            prompt.confirm(input.getText().toString())))
                    .setNegativeButton("Cancel",
                            (d, w) -> result.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onBeforeUnloadPrompt(
                GeckoSession session, BeforeUnloadPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage("Leave this page? Changes you made may not be saved.")
                    .setPositiveButton("Leave", (d, w) -> result.complete(
                            prompt.confirm(AllowOrDeny.ALLOW)))
                    .setNegativeButton("Stay", (d, w) -> result.complete(
                            prompt.confirm(AllowOrDeny.DENY)))
                    .setOnCancelListener(d -> result.complete(
                            prompt.confirm(AllowOrDeny.DENY)))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onRepostConfirmPrompt(
                GeckoSession session, RepostConfirmPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage("To display this page, the browser must resend "
                            + "information you entered earlier.")
                    .setPositiveButton("Resend", (d, w) -> result.complete(
                            prompt.confirm(AllowOrDeny.ALLOW)))
                    .setNegativeButton("Cancel", (d, w) -> result.complete(
                            prompt.confirm(AllowOrDeny.DENY)))
                    .setOnCancelListener(d -> result.complete(
                            prompt.confirm(AllowOrDeny.DENY)))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onAuthPrompt(GeckoSession session,
                AuthPrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(20);
            box.setPadding(pad, dp(4), pad, 0);
            EditText username = new EditText(MainActivity.this);
            username.setHint("Username");
            username.setSingleLine(true);
            if (prompt.authOptions != null && prompt.authOptions.username != null) {
                username.setText(prompt.authOptions.username);
            }
            EditText password = new EditText(MainActivity.this);
            password.setHint("Password");
            password.setSingleLine(true);
            password.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            box.addView(username);
            box.addView(password);
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title))
                    .setMessage(prompt.message)
                    .setView(box)
                    .setPositiveButton("Sign in", (d, w) -> result.complete(
                            prompt.confirm(username.getText().toString(),
                                    password.getText().toString())))
                    .setNegativeButton("Cancel",
                            (d, w) -> result.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> result.complete(prompt.dismiss()))
                    .show();
            return result;
        }

        @Override
        public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession session,
                ChoicePrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            List<ChoicePrompt.Choice> flat = new ArrayList<>();
            flattenChoices(prompt.choices, flat);
            String[] labels = new String[flat.size()];
            boolean[] checked = new boolean[flat.size()];
            for (int i = 0; i < flat.size(); i++) {
                labels[i] = flat.get(i).label == null ? "" : flat.get(i).label;
                checked[i] = flat.get(i).selected;
            }
            AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this)
                    .setTitle(promptTitle(prompt.title));
            if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
                builder.setMultiChoiceItems(labels, checked,
                        (d, which, isChecked) -> checked[which] = isChecked);
                builder.setPositiveButton("OK", (d, w) -> {
                    List<ChoicePrompt.Choice> chosen = new ArrayList<>();
                    for (int i = 0; i < flat.size(); i++) {
                        if (checked[i]) chosen.add(flat.get(i));
                    }
                    result.complete(prompt.confirm(
                            chosen.toArray(new ChoicePrompt.Choice[0])));
                });
                builder.setNegativeButton("Cancel",
                        (d, w) -> result.complete(prompt.dismiss()));
            } else {
                builder.setItems(labels, (d, which) -> result.complete(
                        prompt.confirm(flat.get(which))));
                builder.setNegativeButton("Cancel",
                        (d, w) -> result.complete(prompt.dismiss()));
            }
            builder.setOnCancelListener(d -> result.complete(prompt.dismiss()));
            builder.show();
            return result;
        }

        private void flattenChoices(ChoicePrompt.Choice[] choices,
                List<ChoicePrompt.Choice> out) {
            if (choices == null) return;
            for (ChoicePrompt.Choice choice : choices) {
                if (choice.separator) continue;
                if (choice.items != null && choice.items.length > 0) {
                    flattenChoices(choice.items, out);
                } else {
                    out.add(choice);
                }
            }
        }

        @Override
        public GeckoResult<PromptResponse> onFilePrompt(GeckoSession session,
                FilePrompt prompt) {
            GeckoResult<PromptResponse> result = new GeckoResult<>();
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            String[] mimes = prompt.mimeTypes;
            if (mimes == null || mimes.length == 0) {
                intent.setType("*/*");
            } else if (mimes.length == 1) {
                intent.setType(mimes[0]);
            } else {
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
            }
            if (prompt.type == FilePrompt.Type.MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            pendingFilePrompt = prompt;
            pendingFileResult = result;
            try {
                startActivityForResult(intent, REQ_FILE_PICKER);
            } catch (Exception e) {
                pendingFilePrompt = null;
                pendingFileResult = null;
                result.complete(prompt.dismiss());
                Toast.makeText(MainActivity.this,
                        "No file picker available", Toast.LENGTH_SHORT).show();
            }
            return result;
        }
    }

    /** Camera/mic/location and other site permission prompts. */
    private final class PermissionDelegate
            implements GeckoSession.PermissionDelegate {
        private final Tab tab;

        PermissionDelegate(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onAndroidPermissionsRequest(GeckoSession session,
                String[] permissions, Callback callback) {
            List<String> missing = new ArrayList<>();
            for (String permission : permissions) {
                if (checkSelfPermission(permission)
                        != PackageManager.PERMISSION_GRANTED) {
                    missing.add(permission);
                }
            }
            if (missing.isEmpty()) {
                callback.grant();
                return;
            }
            pendingAndroidPermCallback = callback;
            requestPermissions(missing.toArray(new String[0]), REQ_ANDROID_PERMS);
        }

        @Override
        public GeckoResult<Integer> onContentPermissionRequest(
                GeckoSession session, ContentPermission perm) {
            String origin = originOf(perm.uri);
            String name = contentPermissionName(perm.permission);
            if (perm.permission == PERMISSION_AUTOPLAY_INAUDIBLE) {
                return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
            }
            String key = origin + "|" + name;
            Boolean stored = storedDecision(tab, key);
            if (stored != null) {
                return GeckoResult.fromValue(stored
                        ? ContentPermission.VALUE_ALLOW
                        : ContentPermission.VALUE_DENY);
            }
            GeckoResult<Integer> result = new GeckoResult<>();
            String host = hostOf(origin);
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(host.isEmpty() ? "Site permission" : host)
                    .setMessage("Allow " + (host.isEmpty() ? "this site" : host)
                            + " to " + contentPermissionText(perm.permission)
                            + "?" + (tab.privateMode
                                    ? "\n\nIncognito: this choice is not saved."
                                    : ""))
                    .setPositiveButton("Allow", (d, w) -> {
                        rememberDecision(tab, key, true);
                        if (!tab.privateMode) {
                            runtime.getStorageController().setPermission(
                                    perm, ContentPermission.VALUE_ALLOW);
                        }
                        String[] androidPerms =
                                androidPermsFor(perm.permission);
                        if (androidPerms.length == 0) {
                            result.complete(ContentPermission.VALUE_ALLOW);
                        } else {
                            ensureAndroidPermissions(androidPerms, granted ->
                                    result.complete(granted
                                            ? ContentPermission.VALUE_ALLOW
                                            : ContentPermission.VALUE_DENY),
                                    perm.permission == PERMISSION_GEOLOCATION);
                        }
                    })
                    .setNegativeButton("Block", (d, w) -> {
                        rememberDecision(tab, key, false);
                        if (!tab.privateMode) {
                            runtime.getStorageController().setPermission(
                                    perm, ContentPermission.VALUE_DENY);
                        }
                        result.complete(ContentPermission.VALUE_DENY);
                    })
                    .setOnCancelListener(d ->
                            result.complete(ContentPermission.VALUE_DENY))
                    .show();
            return result;
        }

        @Override
        public void onMediaPermissionRequest(GeckoSession session, String uri,
                MediaSource[] video, MediaSource[] audio, MediaCallback callback) {
            boolean wantsCamera = video != null && video.length > 0;
            boolean wantsMic = audio != null && audio.length > 0;
            String origin = originOf(uri);
            String host = hostOf(origin);
            String cameraKey = origin + "|camera";
            String micKey = origin + "|microphone";

            Boolean cameraStored = wantsCamera
                    ? storedDecision(tab, cameraKey) : Boolean.TRUE;
            Boolean micStored = wantsMic
                    ? storedDecision(tab, micKey) : Boolean.TRUE;
            if (Boolean.FALSE.equals(cameraStored)
                    || Boolean.FALSE.equals(micStored)) {
                callback.reject();
                return;
            }
            Runnable grant = () -> {
                List<String> androidPerms = new ArrayList<>();
                if (wantsCamera) androidPerms.add(Manifest.permission.CAMERA);
                if (wantsMic) androidPerms.add(Manifest.permission.RECORD_AUDIO);
                ensureAndroidPermissions(
                        androidPerms.toArray(new String[0]), granted -> {
                            if (granted) {
                                callback.grant(
                                        wantsCamera ? video[0] : null,
                                        wantsMic ? audio[0] : null);
                            } else {
                                callback.reject();
                            }
                        });
            };
            if (Boolean.TRUE.equals(cameraStored)
                    && Boolean.TRUE.equals(micStored)) {
                grant.run();
                return;
            }
            String what = wantsCamera && wantsMic ? "camera and microphone"
                    : wantsCamera ? "camera" : "microphone";
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(host.isEmpty() ? "Site permission" : host)
                    .setMessage("Allow " + (host.isEmpty() ? "this site" : host)
                            + " to use your " + what + "?"
                            + (tab.privateMode
                                    ? "\n\nIncognito: this choice is not saved."
                                    : ""))
                    .setPositiveButton("Allow", (d, w) -> {
                        if (wantsCamera) rememberDecision(tab, cameraKey, true);
                        if (wantsMic) rememberDecision(tab, micKey, true);
                        grant.run();
                    })
                    .setNegativeButton("Block", (d, w) -> {
                        if (wantsCamera) rememberDecision(tab, cameraKey, false);
                        if (wantsMic) rememberDecision(tab, micKey, false);
                        callback.reject();
                    })
                    .setOnCancelListener(d -> callback.reject())
                    .show();
        }

        private String contentPermissionName(int permission) {
            switch (permission) {
                case PERMISSION_GEOLOCATION: return "geolocation";
                case PERMISSION_DESKTOP_NOTIFICATION: return "notifications";
                case PERMISSION_PERSISTENT_STORAGE: return "persistent-storage";
                case PERMISSION_XR: return "xr";
                case PERMISSION_AUTOPLAY_AUDIBLE: return "autoplay-audible";
                case PERMISSION_MEDIA_KEY_SYSTEM_ACCESS: return "media-key";
                case PERMISSION_TRACKING: return "tracking";
                case PERMISSION_STORAGE_ACCESS: return "storage-access";
                case PERMISSION_LOCAL_DEVICE_ACCESS: return "local-device";
                case PERMISSION_LOCAL_NETWORK_ACCESS: return "local-network";
                default: return "permission-" + permission;
            }
        }

        private String contentPermissionText(int permission) {
            switch (permission) {
                case PERMISSION_GEOLOCATION: return "know your location";
                case PERMISSION_DESKTOP_NOTIFICATION:
                    return "send you notifications";
                case PERMISSION_PERSISTENT_STORAGE:
                    return "store data on your device permanently";
                case PERMISSION_XR: return "use virtual/augmented reality";
                case PERMISSION_AUTOPLAY_AUDIBLE:
                    return "play sound automatically";
                case PERMISSION_MEDIA_KEY_SYSTEM_ACCESS:
                    return "play protected media";
                case PERMISSION_TRACKING: return "track you across sites";
                case PERMISSION_STORAGE_ACCESS:
                    return "access its storage on other sites";
                case PERMISSION_LOCAL_DEVICE_ACCESS:
                    return "access devices on your local network";
                case PERMISSION_LOCAL_NETWORK_ACCESS:
                    return "access your local network";
                default: return "use a protected feature";
            }
        }

        private String[] androidPermsFor(int permission) {
            if (permission == PERMISSION_GEOLOCATION) {
                return new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION};
            }
            return new String[0];
        }
    }
}
