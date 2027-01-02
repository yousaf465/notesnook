// Install the editor-only IME hook in the resolved WebView dependency.
const fs = require("node:fs");
const path = require("node:path");
const root = path.dirname(require.resolve("react-native-webview/package.json", {paths:[__dirname]}));
const file = path.join(root, "android/src/main/java/com/reactnativecommunity/webview/RNCWebView.java");
const src = fs.readFileSync(file, "utf8");
if (src.includes("nn_keyboard_image_receiver")) process.exit(0);
const anchor = "public class RNCWebView extends WebView implements LifecycleEventListener {";
if (!src.includes(anchor) || src.includes("onCreateInputConnection(")) throw Error("Review RNCWebView IME integration");
fs.writeFileSync(file, src.replace(anchor, anchor + `
    @Override @SuppressWarnings("unchecked")
    public android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo info) {
        android.view.inputmethod.InputConnection base = super.onCreateInputConnection(info);
        if (base == null || android.os.Build.VERSION.SDK_INT < 25) return base;
        int key = getResources().getIdentifier("nn_keyboard_image_receiver", "id", getContext().getPackageName());
        if (key == 0 || getTag(key) == null) return base;
        info.contentMimeTypes = new String[]{"image/*"};
        return new android.view.inputmethod.InputConnectionWrapper(base, false) {
            @Override public boolean commitContent(android.view.inputmethod.InputContentInfo item,
                    int flags, android.os.Bundle opts) {
                Object receiver = RNCWebView.this.getTag(key);
                if (receiver instanceof java.util.function.BiPredicate && item != null &&
                        item.getDescription().hasMimeType("image/*")) {
                    return ((java.util.function.BiPredicate<android.view.inputmethod.InputContentInfo, Integer>)
                            receiver).test(item, flags);
                }
                return super.commitContent(item, flags, opts);
            }
        };
    }
`));
