/*
This file is part of the Notesnook project (https://notesnook.com/)

Copyright (C) 2023 Streetwriters (Private) Limited

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

/* eslint-disable @typescript-eslint/no-var-requires */

import React, {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useLayoutEffect,
  useRef,
  useState
} from "react";
import { NativeModules, Platform, Pressable, Text, ViewStyle } from "react-native";
import WebView from "react-native-webview";
import { ShouldStartLoadRequest } from "react-native-webview/lib/WebViewTypes";
import { notesnook } from "../../../e2e/test.ids";
import { db } from "../../common/database";
import BiometricService from "../../services/biometrics";
import {
  ToastManager,
  eSendEvent,
  eSubscribeEvent
} from "../../services/event-manager";
import {
  eEditorReset,
  eOnLoadNote,
  eUnlockNote,
  eUnlockWithBiometrics,
  eUnlockWithPassword
} from "../../utils/events";
import { openLinkInBrowser } from "../../utils/functions";
import EditorOverlay from "./loading";
import { EDITOR_URI } from "./source";
import { EditorProps, useEditorType } from "./tiptap/types";
import { useEditor } from "./tiptap/use-editor";
import { useEditorEvents } from "./tiptap/use-editor-events";
import { syncTabs, useTabStore } from "./tiptap/use-tab-store";
import {
  editorController,
  editorState,
  openInternalLink,
  randId
} from "./tiptap/utils";
import { fluidTabsRef } from "../../utils/global-refs";
import { strings, i18n } from "@notesnook/intl";
import { useVaultStatus } from "../../hooks/use-vault-status";
import { useSettingStore } from "../../stores/use-setting-store";
import { NativeEvents } from "@notesnook/editor-mobile/src/utils/native-events";

const style: ViewStyle = {
  height: "100%",
  maxHeight: "100%",
  width: "100%",
  alignSelf: "center",
  backgroundColor: "transparent"
};
const onShouldStartLoadWithRequest = (request: ShouldStartLoadRequest) => {
  if (request.url.includes("nn://")) {
    openInternalLink(request.url);
    return false;
  } else if (request.url.includes("https")) {
    if (Platform.OS === "ios" && !request.isTopFrame) return true;
    openLinkInBrowser(request.url);
    return false;
  } else {
    return true;
  }
};

const Editor = React.memo(
  forwardRef<
    {
      get: () => useEditorType;
    },
    EditorProps
  >(
    (
      {
        readonly = false,
        noToolbar = false,
        noHeader = false,
        withController = true,
        editorId = "",
        onLoad,
        onChange
      },
      ref
    ) => {
      const editor = useEditor(editorId || "", readonly, onChange);
      const onMessage = useEditorEvents(editor, {
        readonly,
        noToolbar,
        noHeader
      });
      useEffect(() => {
        if (Platform.OS !== "android" || readonly || !withController) return;
        return () => require("./tiptap/picker").watchEditorImage(false);
      }, [readonly, withController]);
      const [pasteTab, setPasteTab] = useState<string>();
      const pendingPaste = useRef<{ tab: string; until: number } | null>(null);
      useEffect(() => {
        if (!pasteTab) return;
        const timeout = setTimeout(() => setPasteTab(undefined), 8000);
        return () => clearTimeout(timeout);
      }, [pasteTab]);
      const [renderKey, setRenderKey] = useState(
        randId("editor-id") + editorId
      );
      useImperativeHandle(ref, () => ({
        get: () => editor
      }));
      useLockedNoteHandler();

      const onError = useCallback(() => {
        setRenderKey(randId("editor-id") + editorId);
        editor.state.current.ready = false;
        editor.state.current.initialLoadCalled = false;
        editor.setLoading(true);
      }, [editor]);

      useEffect(() => {
        const sub = [eSubscribeEvent(eEditorReset, onError)];
        return () => {
          sub.forEach((s) => s?.unsubscribe());
        };
      }, [onError]);

      useLayoutEffect(() => {
        setImmediate(() => {
          onLoad && onLoad();
        });
        // eslint-disable-next-line react-hooks/exhaustive-deps
      }, [onLoad]);

      if (withController) {
        editorController.current = editor;
      }

      return editor.loading ? null : (
        <>
          <WebView
            testID={notesnook.editor.id}
            ref={editor.ref}
            key={renderKey}
            onRenderProcessGone={onError}
            nestedScrollEnabled
            onError={onError}
            injectedJavaScript={`
              globalThis.__DEV__ = ${__DEV__}
              globalThis.readonly=${readonly};
              globalThis.noToolbar=${noToolbar};
              globalThis.noHeader=${noHeader};
              globalThis.LINGUI_LOCALE = "${i18n.locale}";
              globalThis.LINGUI_LOCALE_DATA = ${JSON.stringify({
                [i18n.locale]: i18n.messages
              })};
              globalThis.loadApp();
              if (!globalThis.readonly && ${Platform.OS === "android" && !!withController}) {
                let timer, start, point, menu;
                const dismiss = () => {
                  if (menu) send("nn-dismiss-menu");
                  menu = false;
                };
                const send = name => window.ReactNativeWebView.postMessage(name);
                const inBody = el => el?.closest?.(".s9-native-paste .ProseMirror")?.isContentEditable;
                document.addEventListener("focusin", e => {
                  if (inBody(e.target)) send("nn-ime-on");
                }, true);
                document.addEventListener("focusout", e => {
                  if (inBody(e.target)) send("nn-ime-off");
                }, true);
                if (inBody(document.activeElement)) send("nn-ime-on");
                const stop = () => { clearTimeout(timer); start = null; };
                const hide = () => {
                  stop();
                  dismiss();
                  if (point) send("nn-hide-paste");
                  point = null;
                };
                const locate = (target, x, y) => {
                  if (!target || !target.closest || target.closest("a,button,input,textarea,img,video,[contenteditable=false]")) return;
                  const scroller = target.closest("#editor-container-scroller");
                  const host = scroller && scroller.querySelector(".theme-scope-editor");
                  const body = target.closest(".ProseMirror") ||
                    (host && host.querySelector(".ProseMirror, [contenteditable=true]"));
                  if (!host || !host.classList.contains("s9-native-paste") || !body || !body.isContentEditable || !body.getClientRects().length) return;
                  const blank = !body.contains(target);
                  if (blank && (!host || !(host.contains(target) ||
                    (host.nextElementSibling && host.nextElementSibling.contains(target)) ||
                    (target === scroller && y >= host.getBoundingClientRect().top)))) return;
                  return { body, x, y, blank };
                };
                const show = p => {
                  stop();
                  if (!p || !p.body.isConnected || !p.body.isContentEditable) return;
                  point = p;
                  send("nn-show-paste");
                };
                document.addEventListener("touchstart", e => {
                  hide();
                  if (e.touches.length !== 1) return;
                  const t = e.touches[0];
                  start = locate(e.target, t.clientX, t.clientY);
                  if (start) timer = setTimeout(() => show(start), 500);
                }, true);
                document.addEventListener("touchmove", e => {
                  const p = start || point;
                  if (!p) return;
                  const t = e.touches[0];
                  if (e.touches.length !== 1 || Math.hypot(t.clientX-p.x,t.clientY-p.y) > 14) hide();
                }, true);
                document.addEventListener("touchend", () => {
                  const tap = start;
                  stop();
                  if (!tap) return;
                  timer = setTimeout(() => {
                    const sel = window.getSelection();
                    if (!tap.body.isConnected || !tap.body.isContentEditable ||
                        !sel || !sel.isCollapsed || !tap.body.contains(sel.anchorNode) ||
                        !tap.body.contains(document.activeElement)) return;
                    const r = sel.rangeCount && sel.getRangeAt(0).getBoundingClientRect();
                    const x = r && r.height ? r.left : tap.x;
                    const y = r && r.height ? r.top + r.height / 2 : tap.y;
                    menu = true;
                    send("nn-menu:" + x / innerWidth + ":" + y / innerHeight);
                  }, 165);
                }, true);
                document.addEventListener("touchcancel", stop, true);
                document.addEventListener("scroll", () => { if (start) stop(); dismiss(); }, true);
                document.addEventListener("keydown", hide, true);
                document.addEventListener("beforeinput", hide, true);
                window.addEventListener("blur", hide);
                document.addEventListener("contextmenu", e => {
                  // Android may request a context menu before our hold timer expires.
                  if (!start && !point) show(locate(e.target, e.clientX, e.clientY));
                  if (start || point) e.preventDefault();
                }, true);
                window.nnPlacePasteCursor = () => {
                  const p = point;
                  point = null;
                  if (!p || !p.body.isConnected || !p.body.isContentEditable) return;
                  const body = p.body;
                  let range = !p.blank && document.caretRangeFromPoint &&
                    document.caretRangeFromPoint(p.x, p.y);
                  if (!range || !body.contains(range.startContainer)) {
                    range = document.createRange();
                    range.selectNodeContents(body.lastElementChild || body);
                    range.collapse(false);
                  }
                  body.focus({preventScroll:true});
                  const selection = window.getSelection();
                  selection.removeAllRanges();
                  selection.addRange(range);
                  setTimeout(() => send("nn-paste-ready"), 40);
                };
              }
              true;
          `}
            useSharedProcessPool={false}
            javaScriptEnabled={true}
            focusable={true}
            onContentProcessDidTerminate={onError}
            setSupportMultipleWindows={false}
            overScrollMode="never"
            scrollEnabled={false}
            keyboardDisplayRequiresUserAction={false}
            onShouldStartLoadWithRequest={onShouldStartLoadWithRequest}
            cacheMode="LOAD_DEFAULT"
            cacheEnabled={true}
            domStorageEnabled={true}
            bounces={false}
            setBuiltInZoomControls={false}
            setDisplayZoomControls={false}
            allowFileAccess={true}
            scalesPageToFit={true}
            hideKeyboardAccessoryView={false}
            allowsFullscreenVideo={true}
            allowFileAccessFromFileURLs={true}
            allowsInlineMediaPlayback
            allowUniversalAccessFromFileURLs={true}
            originWhitelist={["*"]}
            source={{
              uri: EDITOR_URI
            }}
            style={style}
            autoManageStatusBarEnabled={false}
            onMessage={(event) => {
              const message = event.nativeEvent.data;
              if (message === "nn-ime-on" || message === "nn-ime-off") {
                if (Platform.OS === "android" && !readonly && withController) {
                  require("./tiptap/picker").watchEditorImage(message === "nn-ime-on");
                }
                return;
              }
              if (message === "nn-dismiss-menu") {
                if (Platform.OS === "android") NativeModules.NNativeModule.hideNoteMenu();
                return;
              }
              if (message.startsWith("nn-menu:")) {
                if (readonly || !withController || Platform.OS !== "android") return;
                const [, x, y] = message.split(":").map(Number);
                const tabs = useTabStore.getState();
                const tab = tabs.currentTab;
                if (!tab || tabs.getTab(tab)?.session?.locked ||
                    !(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return;
                const noteId = tabs.getNoteIdForTab(tab);
                void NativeModules.NNativeModule.showNoteMenu(x, y).then((action: "image" | "history" | false) => {
                  const current = useTabStore.getState();
                  if (!action || current.currentTab !== tab ||
                      current.getNoteIdForTab(tab) !== noteId || current.getTab(tab)?.session?.locked) return;
                  void require("./tiptap/picker").default.pick({
                    type: "clipboard", tabId: tab, noteId, reupload: false,
                    chooseClip: action === "history" ? (text: string) => {
                      const value = JSON.stringify(text);
                      editor.ref.current?.injectJavaScript(`
                        const node = window.getSelection()?.anchorNode;
                        const target = node?.nodeType === 1 ? node : node?.parentElement;
                        const body = target?.closest(".s9-native-paste .ProseMirror");
                        if (body?.isContentEditable) {
                          body.focus({preventScroll:true});
                          document.execCommand("insertText", false, ${value});
                        }
                        true;
                      `);
                    } : undefined
                  });
                });
                return;
              }
              if (message === "nn-hide-paste") {
                setPasteTab(undefined);
                pendingPaste.current = null;
                return;
              }
              if (message === "nn-show-paste" || message === "nn-paste-ready") {
                if (readonly || !withController || Platform.OS !== "android") return;
                const tabs = useTabStore.getState();
                const tab = tabs.currentTab;
                if (!tab || tabs.getTab(tab)?.session?.locked) return;
                if (message === "nn-show-paste") {
                  setPasteTab(tab);
                  return;
                }
                const pending = pendingPaste.current;
                pendingPaste.current = null;
                if (!pending || pending.tab !== tab || Date.now() > pending.until) return;
                void require("./tiptap/picker").default.pick({
                  type: "clipboard",
                  tabId: tab,
                  noteId: tabs.getNoteIdForTab(tab),
                  reupload: false
                });
                return;
              }
              return onMessage?.(event);
            }}
          />
          {pasteTab && !readonly && (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="Paste image from clipboard"
              style={{
                position: "absolute", right: 16, top: 94, zIndex: 50,
                elevation: 6, backgroundColor: "#00885B", borderRadius: 24,
                paddingHorizontal: 20, paddingVertical: 14
              }}
              onPress={() => {
                setPasteTab(undefined);
                if (pasteTab !== useTabStore.getState().currentTab) return;
                pendingPaste.current = { tab: pasteTab, until: Date.now() + 1500 };
                editor.ref.current?.injectJavaScript("window.nnPlacePasteCursor && window.nnPlacePasteCursor(); true;");
              }}
            >
              <Text style={{ color: "#FFFFFF", fontWeight: "600" }}>Paste image</Text>
            </Pressable>
          )}
          <EditorOverlay editor={editor} editorId={editorId} />
        </>
      );
    }
  ),
  () => true
);

export default Editor;

const useLockedNoteHandler = () => {
  const vaultStatus = useVaultStatus();
  const tab = useTabStore((state) => state.getTab(state.currentTab));
  const tabRef = useRef(tab);
  tabRef.current = tab;

  useEffect(() => {
    for (const tab of useTabStore.getState().tabs) {
      const noteId = useTabStore.getState().getTab(tab.id)?.session?.noteId;
      if (!noteId) continue;
      if (tabRef.current && tabRef.current.session?.noteLocked) {
        useTabStore.getState().updateTab(tabRef.current.id, {
          session: {
            locked: true
          }
        });
      }
    }
  }, []);

  useEffect(() => {
    (async () => {
      useTabStore.setState({
        biometryAvailable: !!vaultStatus.isBiometryAvailable,
        biometryEnrolled: !!vaultStatus.biometryEnrolled
      });
      syncTabs("biometry");
    })();
  }, [tab?.id, vaultStatus.biometryEnrolled, vaultStatus.isBiometryAvailable]);

  useEffect(() => {
    const unlockWithBiometrics = async () => {
      try {
        if (!tabRef.current?.session?.noteLocked || !tabRef.current) return;
        const credentials = await BiometricService.getCredentials(
          strings.unlockNote(),
          strings.unlockNoteToOpenInEditor()
        );

        if (
          credentials &&
          credentials?.password &&
          tabRef.current.session?.noteId
        ) {
          const note = await db.vault.open(
            tabRef.current.session?.noteId,
            credentials?.password
          );

          eSendEvent(eOnLoadNote, {
            item: note,
            refresh: true
          });
        } else {
          if (tabRef.current && tabRef.current.session?.locked) {
            editorController.current?.commands.focusPassInput();
          }
        }
      } catch (e) {
        console.error(e);
      }
    };

    const onSubmit = async ({
      password,
      biometrics: enrollBiometrics,
      resolverId
    }: {
      password: string;
      biometrics?: boolean;
      resolverId?: string;
    }) => {
      if (!tabRef.current?.session?.noteId || !tabRef.current) return;

      if (!password || password.trim().length === 0) {
        if (resolverId) {
          editorController.current?.postMessage(NativeEvents.resolve, {
            resolverId,
            data: { success: false, error: strings.passwordNotEntered() }
          });
        }
        return;
      }

      try {
        const note = await db.vault.open(
          tabRef.current?.session?.noteId,
          password
        );

        if (enrollBiometrics && note) {
          try {
            const unlocked = await db.vault.unlock(password);
            if (!unlocked) throw new Error(strings.passwordIncorrect());
            await BiometricService.storeCredentials(password);
            eSendEvent("vaultUpdated");
            ToastManager.show({
              heading: strings.biometricUnlockEnabled(),
              type: "success",
              context: "global"
            });
            const biometry = await BiometricService.isBiometryAvailable();
            const fingerprint = await BiometricService.hasInternetCredentials();
            useTabStore.setState({
              biometryAvailable: !!biometry,
              biometryEnrolled: !!fingerprint
            });
            syncTabs();
          } catch (e) {}
        }

        if (resolverId) {
          editorController.current?.postMessage(NativeEvents.resolve, {
            resolverId,
            data: { success: true }
          });
        }

        eSendEvent(eOnLoadNote, { item: note, refresh: true });
      } catch (e) {
        if (resolverId) {
          editorController.current?.postMessage(NativeEvents.resolve, {
            resolverId,
            data: { success: false, error: strings.passwordIncorrect() }
          });
        }
      }
    };

    const unlock = (forced?: boolean) => {
      const isMovedAway =
        useSettingStore.getState().deviceMode !== "mobile"
          ? false
          : editorState().movedAway;
      if (
        tabRef.current?.session?.locked &&
        useTabStore.getState().biometryAvailable &&
        useTabStore.getState().biometryEnrolled &&
        (!isMovedAway || forced)
      ) {
        setTimeout(() => {
          unlockWithBiometrics();
        }, 150);
      } else {
        if (!editorState().movedAway) {
          setTimeout(() => {
            if (tabRef.current && tabRef.current?.session?.locked) {
              editorController.current?.commands.focus(tabRef.current?.id);
            }
          }, 100);
        }
      }
    };

    const subs = [
      eSubscribeEvent(eUnlockNote, unlock),
      eSubscribeEvent(eUnlockWithBiometrics, () => {
        unlock(true);
      }),
      eSubscribeEvent(eUnlockWithPassword, onSubmit)
    ];

    if (
      tabRef.current?.session?.locked &&
      (fluidTabsRef.current?.page() === "editor" ||
        useSettingStore.getState().deviceMode !== "mobile")
    ) {
      unlock();
    }
    return () => {
      subs.map((s) => s?.unsubscribe());
    };
  }, [tab?.id, tab?.session?.locked]);

  return null;
};
