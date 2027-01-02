package com.streetwriters.notesnook;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.BitmapFactory;
import android.net.Uri;
import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.KeyEvent;
import android.graphics.Rect;
import android.webkit.WebView;
import android.widget.RemoteViews;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.WritableMap;
import com.streetwriters.notesnook.datatypes.Note;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;


public class RCTNNativeModule extends ReactContextBaseJavaModule {
    Intent lastIntent;
    ReactContext mContext;
    static String IntentType = "com.streetwriters.notesnook.IntentType";

    public RCTNNativeModule(ReactApplicationContext reactContext) {
        super(reactContext);
        mContext = reactContext;
    }

    @Override
    public String getName() {
        return "NNativeModule";
    }


    private ActionMode noteMenu;
    private java.lang.ref.WeakReference<View> historyEditor = new java.lang.ref.WeakReference<>(null);
    private static final int HISTORY_ACTION = View.generateViewId();

    @ReactMethod
    public void hideNoteMenu() {
        mContext.runOnUiQueueThread(() -> {
            if (noteMenu != null) noteMenu.finish();
        });
    }

    @ReactMethod
    public void showNoteMenu(double x, double y, Promise result) {
        mContext.runOnUiQueueThread(() -> {
            if (noteMenu != null) noteMenu.finish();
            Activity activity = getCurrentActivity();
            View editor = activity == null ? null : activity.getCurrentFocus();
            if (!(editor instanceof WebView) || !editor.hasWindowFocus()) {
                result.resolve(false);
                return;
            }
            View root = activity.findViewById(android.R.id.content);
            // Anchor to the note without requesting WebView's PROCESS_TEXT actions.
            noteMenu = root.startActionMode(new ActionMode.Callback2() {
                boolean handled;

                @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                    menu.add(Menu.NONE, android.R.id.paste, 0, android.R.string.paste).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                    menu.add(Menu.NONE, HISTORY_ACTION, 1, "Clipboard").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                    menu.add(Menu.NONE, android.R.id.selectAll, 2, android.R.string.selectAll)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                    return true;
                }

                @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                    return false;
                }

                @Override public void onGetContentRect(ActionMode mode, View view, Rect rect) {
                    int[] from = new int[2], to = new int[2];
                    editor.getLocationInWindow(from);
                    root.getLocationInWindow(to);
                    int left = from[0] - to[0] + (int)(x * editor.getWidth());
                    int top = from[1] - to[1] + (int)(y * editor.getHeight());
                    int gap = (int)(16 * root.getResources().getDisplayMetrics().density);
                    rect.set(left, top - gap, left + 1, top + gap);
                }

                @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                    if (handled || activity.getCurrentFocus() != editor || !editor.hasWindowFocus()) {
                        mode.finish();
                        return true;
                    }
                    handled = true;
                    mode.finish();
                    if (item.getItemId() == HISTORY_ACTION) {
                        historyEditor = new java.lang.ref.WeakReference<>(editor);
                        result.resolve("history");
                        return true;
                    }
                    boolean select = item.getItemId() == android.R.id.selectAll;
                    if (!select && item.getItemId() != android.R.id.paste) {
                        result.resolve(false);
                        return true;
                    }
                    if (!select) {
                        try {
                            ClipboardManager cm = mContext.getSystemService(ClipboardManager.class);
                            ClipData clip = cm == null ? null : cm.getPrimaryClip();
                            java.util.LinkedHashSet<String> images = new java.util.LinkedHashSet<>();
                            collectImageSources(clip, images, 0);
                            if (!images.isEmpty()) {
                                result.resolve("image");
                                return true;
                            }
                        } catch (RuntimeException ignored) {
                            // Let WebView attempt a standard paste.
                        }
                    }
                    // Keep plain and rich text inside WebView's normal editing path.
                    long now = android.os.SystemClock.uptimeMillis();
                    int key = select ? KeyEvent.KEYCODE_A : KeyEvent.KEYCODE_V;
                    for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                        editor.dispatchKeyEvent(new KeyEvent(now, now, action, key, 0,
                            KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON));
                    }
                    result.resolve(false);
                    return true;
                }

                @Override public void onDestroyActionMode(ActionMode mode) {
                    if (noteMenu == mode) noteMenu = null;
                    if (!handled) result.resolve(false);
                }
            }, ActionMode.TYPE_FLOATING);
            if (noteMenu == null) result.resolve(false);
        });
    }

    // Use the keyboard's rich-content connection without reading the primary clip.
    private void copyKeyboardImage(android.view.inputmethod.InputContentInfo item, int flags,
                                   Promise result, Runnable afterCopy) {
        boolean grant = (flags & android.view.inputmethod.InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION) != 0;
        try {
            if (grant) item.requestPermission();
            java.util.LinkedHashSet<String> sources = new java.util.LinkedHashSet<>();
            addImageSource(sources, item.getContentUri().toString());
            mContext.runOnNativeModulesQueueThread(() -> {
                try {
                    copyImageSources(sources, result, afterCopy);
                } finally {
                    if (grant) {
                        try { item.releasePermission(); } catch (RuntimeException ignored) {}
                    }
                }
            });
        } catch (RuntimeException error) {
            result.reject("CLIP_ACCESS", "The keyboard could not share this image.");
            mContext.runOnUiQueueThread(afterCopy);
        }
    }

    private final java.util.concurrent.atomic.AtomicReference<Promise> keyboardRequest =
            new java.util.concurrent.atomic.AtomicReference<>();
    private java.lang.ref.WeakReference<WebView> keyboardView = new java.lang.ref.WeakReference<>(null);

    @ReactMethod
    public void watchEditorImage(boolean enabled, Promise result) {
        mContext.runOnUiQueueThread(() -> {
            Activity activity = getCurrentActivity();
            View focus = activity == null ? null : activity.getCurrentFocus();
            WebView old = keyboardView.get();
            Promise previous = keyboardRequest.getAndSet(null);
            if (previous != null) previous.resolve(null);
            int key = R.id.nn_keyboard_image_receiver;
            if (old != null && (!enabled || old != focus)) {
                old.setTag(key, null);
                keyboardView.clear();
            }
            if (!enabled || !(focus instanceof WebView) || Build.VERSION.SDK_INT < 25) {
                result.resolve(null);
                return;
            }
            WebView view = (WebView) focus;
            keyboardRequest.set(result);
            keyboardView = new java.lang.ref.WeakReference<>(view);
            boolean restart = view.getTag(key) == null;
            java.util.function.BiPredicate<android.view.inputmethod.InputContentInfo, Integer> receiver =
                    (item, flags) -> {
                        if (!"content".equals(item.getContentUri().getScheme()) ||
                                !keyboardRequest.compareAndSet(result, null)) return false;
                        copyKeyboardImage(item, flags, result, () -> {});
                        return true;
                    };
            view.setTag(key, receiver);
            if (restart) {
                android.view.inputmethod.InputMethodManager ime =
                        activity.getSystemService(android.view.inputmethod.InputMethodManager.class);
                if (ime != null) ime.restartInput(view);
            }
        });
    }

    @ReactMethod
    public void chooseKeyboardClip(Promise result) {
        mContext.runOnUiQueueThread(() -> {
            Activity activity = getCurrentActivity();
            View editor = historyEditor.get();
            historyEditor.clear();
            if (activity == null || activity.isFinishing() || activity.isDestroyed() ||
                    editor == null || !editor.isAttachedToWindow() || Build.VERSION.SDK_INT < 25) {
                result.reject("CLIP_FOCUS", "Tap inside the note and choose Clipboard again.");
                return;
            }
            // The activity content can extend underneath the IME. Keep this input
            // above it in its own focusable window, independent of WebView focus.
            android.widget.LinearLayout bar = new android.widget.LinearLayout(activity);
            bar.setBackgroundColor(0xff242424);
            android.widget.PopupWindow strip = new android.widget.PopupWindow(bar, -1, -2, true);
            strip.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff242424));
            strip.setInputMethodMode(android.widget.PopupWindow.INPUT_METHOD_NEEDED);
            strip.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            strip.setOutsideTouchable(true);
            java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable close = strip::dismiss;
            strip.setOnDismissListener(() -> {
                if (editor.isAttachedToWindow() && !activity.isFinishing()) editor.requestFocus();
                if (done.compareAndSet(false, true)) result.resolve(null);
            });
            // Ask the native editor for its actual system commands after layout.
            // Dispatch only the history command, never a shortcut for the primary clip.
            android.widget.EditText field = new android.widget.EditText(activity) {
                @Override public boolean onTextContextMenuItem(int id) {
                    if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) return false;
                    return super.onTextContextMenuItem(id);
                }

                private boolean requested;
                private boolean triedToolbar;
                @Override public void onWindowFocusChanged(boolean focused) {
                    super.onWindowFocusChanged(focused);
                    if (!focused || requested || done.get()) return;
                    requested = true;
                    post(() -> {
                        if (!strip.isShowing() || done.get()) return;
                        requestFocus();
                        android.view.inputmethod.InputMethodManager ime =
                                activity.getSystemService(android.view.inputmethod.InputMethodManager.class);
                        if (ime != null) ime.showSoftInput(this, 0);
                        if ("samsung".equalsIgnoreCase(Build.MANUFACTURER)) {
                            postDelayed(() -> {
                                if (hasFocus() && hasWindowFocus() && !done.get() && isLaidOut()) {
                                    showContextMenu(getWidth() / 2f, getHeight() / 2f);
                                }
                            }, 350);
                        }
                    });
                }

                @Override public void onCreateContextMenu(android.view.ContextMenu menu) {
                    super.onCreateContextMenu(menu);
                    int historyId = View.NO_ID;
                    for (int i = 0; i < menu.size(); i++) {
                        MenuItem action = menu.getItem(i);
                        int id = action.getItemId();
                        if (id <= 0 || id == android.R.id.paste || id == android.R.id.pasteAsPlainText
                                || !action.isEnabled() || !action.isVisible() || action.getIntent() != null) continue;
                        if ("Clipboard".equalsIgnoreCase(String.valueOf(action.getTitle()).trim())) {
                            historyId = id;
                            break;
                        }
                    }
                    if (historyId != View.NO_ID && hasFocus() && hasWindowFocus() && !done.get()) {
                        if (!menu.performIdentifierAction(historyId, Menu.FLAG_PERFORM_NO_CLOSE)) {
                            onTextContextMenuItem(historyId);
                        }
                    }
                    menu.clear();
                    if (historyId == View.NO_ID && !triedToolbar && !done.get()) {
                        triedToolbar = true;
                        // Some builds expose history only in the insertion toolbar.
                        post(() -> {
                            if (hasWindowFocus() && hasFocus() && !done.get()) performLongClick();
                        });
                    }
                }

                @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                    if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                        close.run();
                        return true;
                    }
                    return super.onKeyPreIme(keyCode, event);
                }

                @Override public android.view.inputmethod.InputConnection onCreateInputConnection(
                        android.view.inputmethod.EditorInfo info) {
                    android.view.inputmethod.InputConnection base = super.onCreateInputConnection(info);
                    if (base == null) return null;
                    info.contentMimeTypes = new String[]{"image/*"};
                    return new android.view.inputmethod.InputConnectionWrapper(base, false) {
                        @Override public boolean commitContent(
                                android.view.inputmethod.InputContentInfo item, int flags, Bundle opts) {
                            if (item == null || !"content".equals(item.getContentUri().getScheme())
                                    || !done.compareAndSet(false, true)) return false;
                            copyKeyboardImage(item, flags, result, close);
                            return true;
                        }
                    };
                }
            };
            field.setHint("Tap Clipboard on your keyboard");
            field.setHintTextColor(0xffcccccc);
            field.setTextColor(0xffffffff);
            field.setTextSize(14);
            field.setSingleLine(true);
            field.setSaveEnabled(false);
            field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
            if (Build.VERSION.SDK_INT >= 26) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setFilters(new android.text.InputFilter[]{(src, start, end, dest, dstart, dend) -> {
                if (end > start && done.compareAndSet(false, true)) {
                    WritableMap value = Arguments.createMap();
                    value.putString("selectedText", src.subSequence(start, end).toString());
                    field.post(() -> {
                        close.run();
                        result.resolve(value);
                    });
                }
                return "";
            }});
            android.widget.Button cancel = new android.widget.Button(activity);
            cancel.setText("×");
            cancel.setContentDescription("Close clipboard");
            cancel.setOnClickListener(v -> close.run());
            bar.addView(field, new android.widget.LinearLayout.LayoutParams(0, -2, 1f));
            bar.addView(cancel);
            field.setCustomInsertionActionModeCallback(new ActionMode.Callback() {
                @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                    for (int i = 0; i < menu.size(); i++) {
                        MenuItem item = menu.getItem(i);
                        int id = item.getItemId();
                        if (id > 0 && id != android.R.id.paste && id != android.R.id.pasteAsPlainText
                                && item.isEnabled() && item.isVisible() && item.getIntent() == null
                                && "Clipboard".equalsIgnoreCase(String.valueOf(item.getTitle()).trim())) {
                            field.post(() -> {
                                if (field.hasWindowFocus() && field.hasFocus() && !done.get()) {
                                    menu.performIdentifierAction(id, Menu.FLAG_PERFORM_NO_CLOSE);
                                }
                                mode.finish();
                            });
                            return true;
                        }
                    }
                    return false;
                }
                @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
                @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) { return false; }
                @Override public void onDestroyActionMode(ActionMode mode) {}
            });
            field.setFocusableInTouchMode(true);
            field.setShowSoftInputOnFocus(true);
            try {
                strip.showAtLocation(editor, android.view.Gravity.BOTTOM, 0, 0);
                field.requestFocus();
            } catch (WindowManager.BadTokenException e) {
                if (done.compareAndSet(false, true)) result.reject("CLIP_WINDOW", "Reopen the note and try Clipboard again.");
            }
        });
    }

    // Read only on an explicit paste. Never expose the source URI to cleanup code.
    // Only use shared content and inline image bytes. Never follow web or file links.
    private static void addImageSource(java.util.LinkedHashSet<String> sources, String value) {
        if (value == null || sources.size() >= 12) return;
        if (value.startsWith("content://") || value.startsWith("data:image/")) sources.add(value);
    }

    private static void collectImageSources(ClipData clip, java.util.LinkedHashSet<String> sources, int depth) {
        if (clip == null || depth > 1) return;
        for (int i = 0; i < Math.min(clip.getItemCount(), 16); i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item.getUri() != null) addImageSource(sources, item.getUri().toString());
            Intent intent = item.getIntent();
            if (intent != null) {
                addImageSource(sources, intent.getDataString());
                try {
                    Object stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                    if (stream instanceof Uri) addImageSource(sources, stream.toString());
                    if (stream == null && Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                        java.util.ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                        if (uris != null) for (Uri uri : uris) {
                            if (uri != null) addImageSource(sources, uri.toString());
                        }
                    }
                    collectImageSources(intent.getClipData(), sources, depth + 1);
                } catch (RuntimeException ignored) { }
            }
            CharSequence text = item.getText();
            if (text != null) addImageSource(sources, text.toString().trim());
            if (text instanceof android.text.Spanned) {
                android.text.Spanned spans = (android.text.Spanned) text;
                for (android.text.style.ImageSpan span : spans.getSpans(
                        0, spans.length(), android.text.style.ImageSpan.class)) {
                    addImageSource(sources, span.getSource());
                }
            }
            String html = item.getHtmlText();
            if (html != null) {
                java.util.regex.Matcher tag = java.util.regex.Pattern.compile(
                    "(?i)<img\\b[^>]*?\\s+src\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(html);
                if (tag.find()) addImageSource(sources, tag.group(1).replace("&amp;", "&"));
            }
        }
    }

    private InputStream openImageSource(String source) throws java.io.IOException {
        if (source.startsWith("data:image/")) {
            int comma = source.indexOf(',');
            if (comma < 0 || comma > 80 || !source.substring(0, comma).endsWith(";base64") ||
                    source.length() > 23 * 1024 * 1024) return null;
            return new java.io.ByteArrayInputStream(android.util.Base64.decode(
                    source.substring(comma + 1), android.util.Base64.DEFAULT));
        }
        Uri uri = Uri.parse(source);
        if (!"content".equals(uri.getScheme()) || uri.getAuthority() == null) return null;
        android.content.ContentResolver resolver = mContext.getContentResolver();
        try {
            InputStream stream = resolver.openInputStream(uri);
            if (stream != null) return stream;
        } catch (java.io.FileNotFoundException ignored) { }
        android.content.res.AssetFileDescriptor fd =
                resolver.openTypedAssetFileDescriptor(uri, "image/*", null);
        if (fd == null) return null;
        try {
            return fd.createInputStream();
        } catch (java.io.IOException e) {
            fd.close();
            throw e;
        }
    }

    @ReactMethod
    public void copyClipboardImage(Promise promise) {
        java.util.LinkedHashSet<String> sources = new java.util.LinkedHashSet<>();
        try {
            ClipboardManager manager = mContext.getSystemService(ClipboardManager.class);
            ClipData clip = manager == null ? null : manager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                promise.reject("CLIP_EMPTY", "Android did not share a clipboard item.");
                return;
            }
            collectImageSources(clip, sources, 0);
        } catch (RuntimeException e) {
            promise.reject("CLIP_ACCESS", "Android could not share the clipboard.");
            return;
        }
        if (sources.isEmpty()) {
            promise.reject("CLIP_UNAVAILABLE", "The clipboard has no accessible image. Smart Select may have saved it to Gallery.");
            return;
        }
        copyImageSources(sources, promise, () -> {});
    }

    private void copyImageSources(java.util.LinkedHashSet<String> sources, Promise promise, Runnable afterCopy) {
        boolean tooLarge = false;
        boolean unsupported = false;
        for (String source : sources) {
            File temp = null;
            try {
                temp = File.createTempFile("clipboard-", ".img", mContext.getCacheDir());
                try (InputStream in = openImageSource(source);
                     FileOutputStream out = new FileOutputStream(temp)) {
                    if (in == null) continue;
                    byte[] buffer = new byte[32768];
                    int total = 0;
                    for (int n; (n = in.read(buffer)) != -1;) {
                        total += n;
                        if (total > 16 * 1024 * 1024) break;
                        out.write(buffer, 0, n);
                    }
                    if (total > 16 * 1024 * 1024) {
                        tooLarge = true;
                        continue;
                    }
                }
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(temp.getAbsolutePath(), bounds);
                String mime = bounds.outMimeType;
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || mime == null ||
                        !mime.matches("image/(png|jpeg|webp|gif)")) {
                    unsupported = true;
                    continue;
                }
                WritableMap result = Arguments.createMap();
                result.putString("path", temp.getAbsolutePath());
                result.putString("mime", mime);
                result.putString("filename", "clipboard-" + System.currentTimeMillis() + "." + mime.substring(6));
                result.putInt("width", bounds.outWidth);
                result.putInt("height", bounds.outHeight);
                result.putDouble("size", temp.length());
                mContext.runOnUiQueueThread(() -> {
                    afterCopy.run();
                    promise.resolve(result);
                });
                temp = null;
                return;
            } catch (Exception ignored) {
                // A provider may deny one representation but grant another.
            } finally {
                if (temp != null) temp.delete();
            }
        }
        mContext.runOnUiQueueThread(afterCopy);
        if (tooLarge) promise.reject("CLIP_SIZE", "Clipboard image exceeds 16 MB.");
        else if (unsupported) promise.reject("CLIP_FORMAT", "Use a PNG, JPEG, WebP or GIF image.");
        else promise.reject("CLIP_ACCESS", "Android did not grant access to the copied image.");
    }

    @ReactMethod
    public void setBackgroundColor(final String color) {
        try {
           getCurrentActivity().getWindow().getDecorView().setBackgroundColor(Color.parseColor(color));
        } catch (Exception e) {

        }
    }

    @ReactMethod
    public void getActivityName(Promise promise) {
        try {
            promise.resolve(getCurrentActivity().getClass().getSimpleName());
        } catch (Exception e) {
            promise.resolve(null);
        }
    }

    @ReactMethod
    public void setSecureMode(final boolean mode) {
        try {

            getCurrentActivity().runOnUiThread(() -> {

                try {
                    if (mode)
                        getCurrentActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    else
                        getCurrentActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                } catch (Exception e) {
                }

            });
        } catch (Exception e) {

        }
    }

    @ReactMethod(isBlockingSynchronousMethod = true)
    public int getWidgetId() {
        return NotePreviewConfigureActivity.appWidgetId;
    }

    @ReactMethod
    public void setString(final String storeName, final String key, final String value) {
        SharedPreferences details = getReactApplicationContext().getSharedPreferences(storeName, Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = details.edit();
        edit.putString(key, value);
        edit.apply();
    }

    @ReactMethod
    public void removeString(final String storeName, final String key) {
        SharedPreferences details = getReactApplicationContext().getSharedPreferences(storeName, Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = details.edit();
        edit.remove(key);
        edit.apply();
    }

    @ReactMethod
    public void getString(final String storeName, final String key, Promise promise) {
        SharedPreferences details = getReactApplicationContext().getSharedPreferences(storeName, Context.MODE_PRIVATE);
        String value = details.getString(key, "");
        promise.resolve(value.isEmpty() ? null : value);
    }

    @ReactMethod
    public void saveAndFinish() {
        NotePreviewConfigureActivity.saveAndFinish(mContext);
    }

    @ReactMethod(isBlockingSynchronousMethod = true)
    public WritableMap getIntent() {
        WritableMap map = Arguments.createMap();
        if (getCurrentActivity() != null) {
            Intent intent = getCurrentActivity().getIntent();
            Bundle extras = getCurrentActivity().getIntent().getExtras();

            if (extras != null && intent != lastIntent) {
                lastIntent = intent;
                if (Objects.equals(extras.getString(IntentType), "NewReminder")) {
                    map.putString(ReminderWidgetProvider.NewReminder, extras.getString(ReminderWidgetProvider.NewReminder));
                } else if (Objects.equals(extras.getString(IntentType), "OpenReminder")) {
                    map.putString(ReminderWidgetProvider.OpenReminderId, extras.getString(ReminderWidgetProvider.OpenReminderId));
                } else if (Objects.equals(extras.getString(IntentType), "OpenNote")) {
                    map.putString(NotePreviewWidget.OpenNoteId, extras.getString(NotePreviewWidget.OpenNoteId));
                }

            }
        }
        return map;
    }

    @ReactMethod
    public void cancelAndFinish() {
        NotePreviewConfigureActivity.activity.setResult(Activity.RESULT_CANCELED);
        NotePreviewConfigureActivity.activity.finish();
    }

    @ReactMethod
    public void getWidgetNotes(Promise promise) {
        WritableArray arr = Arguments.createArray();
        for (Note note : WidgetUtils.getWidgetNotes(getReactApplicationContext()).values()) {
            arr.pushString(note.getId());
        }
        promise.resolve(arr);
    }

    @ReactMethod
    public void hasWidgetNote(final String noteId, Promise promise) {
        boolean found = false;
        for (Note note : WidgetUtils.getWidgetNotes(getReactApplicationContext()).values()) {
            if (note.getId().equals(noteId)) {
                found = true;
                break;
            }
        }
        promise.resolve(found);
    }

    @ReactMethod
    public void updateWidgetNote(final String noteId, final String data) {
        SharedPreferences pref = getReactApplicationContext().getSharedPreferences(WidgetUtils.PREFERENCES, Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = pref.edit();
        List<Integer> ids = new ArrayList<>();

        // Match on the note's id, not on the raw JSON containing it somewhere: a note whose body
        // happens to mention another note's id is not the same note.
        for (Map.Entry<Integer, Note> entry : WidgetUtils.getWidgetNotes(getReactApplicationContext()).entrySet()) {
            if (!noteId.equals(entry.getValue().getId())) continue;
            edit.putString(String.valueOf(entry.getKey()), data);
            ids.add(entry.getKey());
        }
        edit.apply();

        for (int id : ids) {
            NotePreviewWidget.updateAppWidget(mContext, AppWidgetManager.getInstance(mContext), id);
        }
    }

    /**
     * Redraws every widget from scratch. Needed because the app can be stopped while its widgets
     * stay on the home screen: clearing app data empties the store without the widgets ever being
     * told, so they keep showing content that is gone until something forces a redraw.
     */
    @ReactMethod
    public void refreshWidgets() {
        WidgetUtils.refreshAll(mContext);
    }

    @ReactMethod
    public void updateReminderWidget() {
        AppWidgetManager wm = AppWidgetManager.getInstance(mContext);
        int[] ids = wm.getAppWidgetIds(ComponentName.createRelative(mContext.getPackageName(), ReminderWidgetProvider.class.getName()));
        for (int id: ids) {
            Log.d("Reminders", "Updating" + id);
            RemoteViews views = new RemoteViews(mContext.getPackageName(), R.layout.widget_reminders);
            // The rows are part of this update, so there is nothing left to invalidate afterwards.
            ReminderWidgetProvider.updateAppWidget(mContext, wm, id, views);
        }
    }

    @ReactMethod
    public void updatePinnedNotesWidget() {
        AppWidgetManager wm = AppWidgetManager.getInstance(mContext);
        int[] ids = wm.getAppWidgetIds(ComponentName.createRelative(mContext.getPackageName(), PinnedNotesWidgetProvider.class.getName()));
        for (int id: ids) {
            Log.d("PinnedNotes", "Updating" + id);
            RemoteViews views = new RemoteViews(mContext.getPackageName(), R.layout.widget_pinned_notes);
            PinnedNotesWidgetProvider.updateAppWidget(mContext, wm, id, views);
        }
    }

    @ReactMethod(isBlockingSynchronousMethod = true)
    public boolean isGestureNavigationEnabled() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                String navBarMode = Settings.Secure.getString(
                        mContext.getContentResolver(),
                        "navigation_mode"
                );
                return "2".equals(navBarMode);
            } catch (Exception e) {
                return false;
            }
        } else {
            return false;
        }
    }

    @ReactMethod
    public void addShortcut(final String id, final String type, final String title, final String description, final String color, Promise promise) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            promise.reject("UNSUPPORTED", "Pinned launcher shortcuts require Android 8.0 or higher");
            return;
        }

        try {
            ShortcutManager shortcutManager = mContext.getSystemService(ShortcutManager.class);
            if (shortcutManager == null) {
                promise.reject("ERROR", "ShortcutManager not available");
                return;
            }

            String uri = "nn://" + type + "/" + id;
            Intent intent = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
            intent.setPackage(mContext.getPackageName());

            Icon icon = createLetterIcon(type, title, color);
            ShortcutInfo shortcut = new ShortcutInfo.Builder(mContext, id)
                    .setShortLabel(title)
                    .setLongLabel(description != null && !description.isEmpty() ? description : title)
                    .setIcon(icon)
                    .setCategories(Set.of(type))
                    .setIntent(intent)
                    .build();

            shortcutManager.requestPinShortcut(shortcut, null);
            promise.resolve(true);
        } catch (Exception e) {
            promise.reject("ERROR", e.getMessage());
        }
    }

    @ReactMethod
    public void removeShortcut(final String id, Promise promise) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            promise.reject("UNSUPPORTED", "Pinned launcher shortcuts require Android 8.0 or higher");
            return;
        }

        try {
            ShortcutManager shortcutManager = mContext.getSystemService(ShortcutManager.class);
            if (shortcutManager == null) {
                promise.reject("ERROR", "ShortcutManager not available");
                return;
            }

            shortcutManager.disableShortcuts(java.util.Collections.singletonList(id));
            promise.resolve(true);
        } catch (Exception e) {
            promise.reject("ERROR", e.getMessage());
        }
    }

    @ReactMethod
    public void updateShortcut(final String id, final String type, final String title, final String description,final String color, Promise promise) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            promise.reject("UNSUPPORTED", "Pinned launcher shortcuts require Android 8.0 or higher");
            return;
        }

        try {
            ShortcutManager shortcutManager = mContext.getSystemService(ShortcutManager.class);
            if (shortcutManager == null) {
                promise.reject("ERROR", "ShortcutManager not available");
                return;
            }

            // Get existing shortcut to preserve icon and intent
            List<ShortcutInfo> shortcuts = shortcutManager.getPinnedShortcuts();
            ShortcutInfo existingShortcut = null;
            for (ShortcutInfo s : shortcuts) {
                if (s.getId().equals(id)) {
                    existingShortcut = s;
                    break;
                }
            }

            if (existingShortcut == null) {
                return;
            }
            Icon icon = createLetterIcon(type, title, color);
            ShortcutInfo updatedShortcut = new ShortcutInfo.Builder(mContext, id)
                    .setShortLabel(title)
                    .setIcon(icon)
                    .setLongLabel(description != null && !description.isEmpty() ? description : title)
                    .setIntent(existingShortcut.getIntent())
                    .build();

            shortcutManager.updateShortcuts(java.util.Collections.singletonList(updatedShortcut));
            promise.resolve(true);
        } catch (Exception e) {
            promise.reject("ERROR", e.getMessage());
        }
    }

    @ReactMethod
    public void removeAllShortcuts(Promise promise) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            promise.reject("UNSUPPORTED", "Pinned launcher shortcuts require Android 8.0 or higher");
            return;
        }

        try {
            ShortcutManager shortcutManager = mContext.getSystemService(ShortcutManager.class);
            if (shortcutManager == null) {
                promise.reject("ERROR", "ShortcutManager not available");
                return;
            }

            List<ShortcutInfo> pinnedShortcuts = shortcutManager.getPinnedShortcuts();
            if (!pinnedShortcuts.isEmpty()) {
                List<String> ids = new ArrayList<>();
                for (ShortcutInfo shortcut : pinnedShortcuts) {
                    ids.add(shortcut.getId());
                }
                shortcutManager.disableShortcuts(ids);
            }
            promise.resolve(true);
        } catch (Exception e) {
            promise.reject("ERROR", e.getMessage());
        }
    }

    @ReactMethod
    public void getAllShortcuts(Promise promise) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        ShortcutManager shortcutManager = mContext.getSystemService(ShortcutManager.class);
        WritableArray shortcuts = Arguments.createArray();
        List<ShortcutInfo> infos = shortcutManager.getPinnedShortcuts();

        for (ShortcutInfo info: infos) {
            WritableMap data = Arguments.createMap();
            data.putString("id", info.getId());
            if (info.getShortLabel() != null) {
                data.putString("title", info.getShortLabel().toString());
            }

            if (info.getLongLabel() != null) {
                data.putString("description", info.getLongLabel().toString());
            }


            if (!Objects.requireNonNull(info.getCategories()).isEmpty()) {
                if (info.getCategories().contains("note")) {
                    data.putString("type", "note");
                } else if (info.getCategories().contains("notebook")) {
                    data.putString("type", "notebook");
                } else if (info.getCategories().contains("tag")) {
                    data.putString("type", "tag");
                } else if (info.getCategories().contains("color")) {
                    data.putString("type", "color");
                }
            }
            shortcuts.pushMap(data);
        }
        promise.resolve(shortcuts);
    }

    private Icon createLetterIcon(String type, String title, String colorCode) {

        String letter = type.contains("tag") ? "#" : title != null && !title.isEmpty()
                ? title.substring(0, 1).toUpperCase()
                : "?";
        int color = type.equals("color") ? Color.parseColor(colorCode) : getColorForLetter(letter);
        
        if (type.equals("notebook")) return Icon.createWithResource(mContext, R.drawable.ic_notebook);
        // Use a larger canvas and fill it completely to avoid white borders from launcher masking.
        int iconSize = 256;
        Bitmap bitmap = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        if (type.equals("color")) {
            Paint backgroundPaint = new Paint();
            backgroundPaint.setColor(color);
            backgroundPaint.setAntiAlias(true);
            canvas.drawCircle(iconSize / 2, iconSize / 2, iconSize/2, backgroundPaint);
        } else {
            Paint textPaint = new Paint();
            textPaint.setColor(color);
            textPaint.setTextSize(130);
            textPaint.setAntiAlias(true);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));

            float x = iconSize / 2f;
            float y = (iconSize / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f);

            canvas.drawText(letter, x, y, textPaint);
        }

        return Icon.createWithBitmap(bitmap);
    }

    private int getColorForLetter(String letter) {
        int[] colors = {
            0xFF1976D2, // Blue
            0xFFD32F2F, // Red
            0xFF388E3C, // Green
            0xFFF57C00, // Orange
            0xFF7B1FA2, // Purple
            0xFF0097A7, // Cyan
            0xFFC2185B, // Pink
            0xFF455A64, // Blue Grey
            0xFF6A1B9A, // Deep Purple
            0xFF00796B, // Teal
            0xFF512DA8, // Indigo
            0xFF1565C0  // Dark Blue
        };
        
        int hash = Math.abs(letter.hashCode());
        return colors[hash % colors.length];
    }

}
