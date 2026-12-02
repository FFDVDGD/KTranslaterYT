import { createRequire } from "node:module";

function loadBabel(sourceDir) {
  const fromSource = createRequire(`${sourceDir}/package.json`);
  const fromBabel = createRequire(fromSource.resolve("@babel/core/package.json"));
  const parser = fromBabel("@babel/parser");
  const traverseModule = fromBabel("@babel/traverse");
  const generateModule = fromBabel("@babel/generator");
  const templateModule = fromBabel("@babel/template");
  const t = fromBabel("@babel/types");
  return {
    parser,
    traverse: traverseModule.default || traverseModule,
    generate: generateModule.default || generateModule,
    template: templateModule.default || templateModule,
    t,
  };
}

function getI18nKey(node, t) {
  if (
    t.isCallExpression(node) &&
    t.isIdentifier(node.callee, { name: "i18n" }) &&
    t.isStringLiteral(node.arguments[0])
  ) {
    return node.arguments[0].value;
  }
  return null;
}

function getJsxAttribute(openingEl, name, t) {
  return openingEl.attributes.find(
    (attr) => t.isJSXAttribute(attr) && t.isJSXIdentifier(attr.name, { name })
  );
}

function getJsxStringAttr(openingEl, name, t) {
  const attr = getJsxAttribute(openingEl, name, t);
  if (!attr) return null;
  if (t.isStringLiteral(attr.value)) return attr.value.value;
  if (t.isJSXExpressionContainer(attr.value) && t.isStringLiteral(attr.value.expression)) {
    return attr.value.expression.value;
  }
  return null;
}

function getJsxI18nAttrKey(openingEl, name, t) {
  const attr = getJsxAttribute(openingEl, name, t);
  if (attr && t.isJSXExpressionContainer(attr.value)) {
    return getI18nKey(attr.value.expression, t);
  }
  return null;
}

function isThisPrivateMember(node, name, t) {
  return (
    t.isMemberExpression(node) &&
    t.isThisExpression(node.object) &&
    t.isPrivateName(node.property) &&
    node.property.id.name === name
  );
}

function isThisPrivateCall(node, name, t) {
  return t.isCallExpression(node) && isThisPrivateMember(node.callee, name, t);
}

function hasDescendantJsx(path, predicate) {
  let matched = false;
  path.traverse({
    JSXOpeningElement(inner) {
      if (predicate(inner.node)) {
        matched = true;
        inner.stop();
      }
    },
  });
  return matched;
}

function assertExact(file, label, actual, expected) {
  if (actual !== expected) {
    throw new Error(`[android-host] ${file}: expected ${label} to match ${expected} time(s), got ${actual}`);
  }
}

function assertMin(file, label, actual, min) {
  if (actual < min) {
    throw new Error(`[android-host] ${file}: expected ${label} to match at least ${min} time(s), got ${actual}`);
  }
}

function assertSetMatched(file, label, matched, expected) {
  const missing = expected.filter((item) => !matched.has(item));
  if (missing.length) {
    throw new Error(`[android-host] ${file}: missing ${label} target(s): ${missing.join(", ")}`);
  }
}

export function createKissPatcher(sourceDir) {
  const { parser, traverse, generate, template, t } = loadBabel(sourceDir);

  const parse = (code) =>
    parser.parse(code, {
      sourceType: "module",
      plugins: ["jsx"],
    });

  const parseStmt = (code) => template.statement.ast(code, { plugins: ["jsx"] });
  const parseStmts = (code) => template.statements.ast(code, { plugins: ["jsx"] });
  const parseExpr = (code) => template.expression.ast(code, { plugins: ["jsx"] });
  const parseClassMembers = (code) => {
    const referenced = new Set([...code.matchAll(/#([A-Za-z_$][\w$]*)/g)].map((m) => m[1]));
    const declared = new Set([...code.matchAll(/^\s*(?:async\s+)?#([A-Za-z_$][\w$]*)\s*(?:[=(])/gm)].map((m) => m[1]));
    const stubs = [...referenced].filter((name) => !declared.has(name)).map((name) => `#${name};`);
    const ast = parse(`class __AndroidPatchHolder__ {\n${stubs.join("\n")}\n${code}\n}`);
    return ast.program.body[0].body.body.slice(stubs.length);
  };
  const parseMethodBody = (code) => {
    const [method] = parseClassMembers(`#__body(subtitle) {\n${code}\n}`);
    return method.body;
  };

  function transform(file, code, visitor) {
    const ast = parse(code);
    visitor(ast);
    return generate(ast, { retainLines: false, comments: false }).code;
  }

  return [
    {
      name: "config/client.js",
      filter: /[\\/]config[\\/]client\.js$/,
      loader: "js",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let hits = 0;
          traverse(ast, {
            VariableDeclarator(path) {
              if (!t.isIdentifier(path.node.id, { name: "CLIENT_EXTS" })) return;
              if (!t.isArrayExpression(path.node.init)) return;
              const alreadyHasAndroid = path.node.init.elements.some(
                (el) => t.isStringLiteral(el, { value: "android" })
              );
              if (!alreadyHasAndroid) {
                path.node.init.elements.unshift(t.stringLiteral("android"));
              }
              hits++;
            },
          });
          assertExact(this.name, "CLIENT_EXTS array", hits, 1);
        });
      },
    },
    {
      name: "libs/storageCoordination.js",
      filter: /[\\/]libs[\\/]storageCoordination\.js$/,
      loader: "js",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let hits = 0;
          traverse(ast, {
            FunctionDeclaration(fnPath) {
              if (!t.isIdentifier(fnPath.node.id, { name: "withStorageLock" })) return;
              fnPath.traverse({
                IfStatement(ifPath) {
                  if (!t.isIdentifier(ifPath.node.test, { name: "isExt" })) return;
                  ifPath.node.test = parseExpr('isExt && process.env.REACT_APP_CLIENT !== "android"');
                  hits++;
                },
              });
            },
          });
          assertExact(this.name, "withStorageLock isExt guard", hits, 1);
        });
      },
    },
    {
      name: "views/Options/OptionsTheme.js",
      filter: /[\\/]views[\\/]Options[\\/]OptionsTheme\.js$/,
      loader: "jsx",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let hits = 0;
          const prelude = parseStmts(`
            import { useEffect as __ktUseEffect } from "react";
            import { useTheme as __ktUseTheme } from "@mui/material/styles";
            function AndroidSystemBars() {
              const { palette } = __ktUseTheme();
              __ktUseEffect(() => {
                globalThis.KissAndroid?.postMessage(JSON.stringify({
                  type: "optionsTheme",
                  dark: palette.mode === "dark",
                  background: palette.background.default,
                  foreground: palette.text.secondary,
                }));
              }, [palette]);
              return null;
            }
          `);
          ast.program.body.unshift(...prelude);
          traverse(ast, {
            ExportDefaultDeclaration(exportPath) {
              exportPath.traverse({
                JSXElement(jsxPath) {
                  if (!t.isJSXIdentifier(jsxPath.node.openingElement.name, { name: "M3Theme" })) return;
                  const marker = t.jsxElement(
                    t.jsxOpeningElement(t.jsxIdentifier("AndroidSystemBars"), [], true),
                    null,
                    [],
                    true
                  );
                  jsxPath.node.children.unshift(marker);
                  hits++;
                  jsxPath.stop();
                },
              });
            },
          });
          assertExact(this.name, "M3Theme wrapper", hits, 1);
        });
      },
    },
    {
      name: "views/Options/Subtitle.js",
      filter: /[\\/]views[\\/]Options[\\/]Subtitle\.js$/,
      loader: "jsx",
      apply(code) {
        const removedRowKeys = [
          "is_skip_ad",
          "youtube_asr_service",
          "youtube_asr_audio_cache_limit",
          "youtube_asr_clear",
          "youtube_asr_clear_audio",
          "is_blur_translation",
          "subtitle_hover_lookup",
          "subtitle_hover_lookup_close_delay",
          "auto_fav_word",
        ];
        const removedRowSet = new Set(removedRowKeys);

        return transform(this.name, code, (ast) => {
          let helperHits = 0;
          let learningSectionHits = 0;
          let summaryRowHits = 0;
          let rememberPositionHits = 0;
          let appearanceSectionHits = 0;
          const matchedRows = new Set();

          traverse(ast, {
            JSXExpressionContainer(path) {
              if (getI18nKey(path.node.expression, t) !== "subtitle_helper_1") return;
              path.node.expression = parseExpr(
                'i18n.language?.startsWith("zh") ? "1. 字幕轨道和外观由安卓 YouTube 管理。" : "1. Android YouTube manages the caption track and appearance."'
              );
              helperHits++;
            },
            JSXElement(path) {
              const opening = path.node.openingElement;
              if (!t.isJSXIdentifier(opening.name)) return;
              const tag = opening.name.name;

              if (tag === "SettingsRow") {
                const key = getJsxI18nAttrKey(opening, "label", t);
                if (key && removedRowSet.has(key)) {
                  matchedRows.add(key);
                  path.remove();
                  return;
                }
                if (key === "video_summary_service") {
                  summaryRowHits++;
                }
              } else if (tag === "SettingsSection") {
                const titleKey = getJsxI18nAttrKey(opening, "title", t);
                if (titleKey === "settings_appearance_group") {
                  appearanceSectionHits++;
                  path.remove();
                  return;
                }
                if (titleKey === "settings_learning_group") {
                  const titleAttr = getJsxAttribute(opening, "title", t);
                  titleAttr.value = t.jsxExpressionContainer(parseExpr('i18n("video_summary", "视频总结")'));
                  learningSectionHits++;
                }
              } else if (tag === "Grid") {
                const hasRememberPosition = hasDescendantJsx(
                  path,
                  (node) =>
                    t.isJSXIdentifier(node.name, { name: "TextField" }) &&
                    getJsxStringAttr(node, "name", t) === "rememberPosition"
                );
                if (hasRememberPosition) {
                  rememberPositionHits++;
                  path.remove();
                }
              }
            },
          });

          assertExact(this.name, "subtitle_helper_1", helperHits, 1);
          assertSetMatched(this.name, "removed SettingsRow", matchedRows, removedRowKeys);
          assertExact(this.name, "settings_learning_group section", learningSectionHits, 1);
          assertExact(this.name, "video_summary_service row", summaryRowHits, 1);
          assertExact(this.name, "rememberPosition Grid", rememberPositionHits, 1);
          assertExact(this.name, "settings_appearance_group section", appearanceSectionHits, 1);
        });
      },
    },
    {
      name: "subtitle/BilingualSubtitleManager.js",
      filter: /[\\/]subtitle[\\/]BilingualSubtitleManager\.js$/,
      loader: "jsx",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let hoverInitHits = 0;
          let createWindowHits = 0;
          let startHits = 0;
          let destroyHits = 0;
          let appendHits = 0;
          let updateSettingHits = 0;
          let translateUpdateHits = 0;
          let updateDisplayHits = 0;

          traverse(ast, {
            ClassMethod(path) {
              if (!t.isIdentifier(path.node.key)) return;
              const name = path.node.key.name;
              if (name === "constructor") {
                path.traverse({
                  IfStatement(ifPath) {
                    if (!isThisPrivateCall(ifPath.node.test, "isHoverLookupEnabled", t)) return;
                    ifPath.remove();
                    hoverInitHits++;
                  },
                });
              } else if (name === "start") {
                startHits++;
                path.traverse({
                  ExpressionStatement(stmtPath) {
                    if (!isThisPrivateCall(stmtPath.node.expression, "createCaptionWindow", t)) return;
                    stmtPath.remove();
                    createWindowHits++;
                  },
                });
                // Sync already-translated cues to native RAM and ensure the first boundary is scheduled.
                path.node.body.body.push(
                  ...parseClassMembers(`
                    #__startInit() {
                      globalThis.kissPlayer?.syncCues?.(this.#formattedSubtitles, this.#setting);
                      if (this.#currentSubtitleIndex === -1) this.#updateCaptionDisplay(null);
                    }
                  `)[0].body.body
                );
              } else if (name === "destroy") {
                path.node.body.body.unshift(parseStmt("globalThis.kissPlayer?.clearCaptions?.();"));
                destroyHits++;
              } else if (name === "appendSubtitles") {
                path.node.body.body.push(
                  ...parseClassMembers(`
                    #__appendSync(newSubtitlesChunk) {
                      globalThis.kissPlayer?.syncCues?.(newSubtitlesChunk, this.#setting);
                    }
                  `)[0].body.body
                );
                appendHits++;
              } else if (name === "updateSetting") {
                path.node.body.body.push(
                  ...parseClassMembers(`
                    #__settingSync() {
                      globalThis.kissPlayer?.updateDisplaySetting?.(this.#setting);
                    }
                  `)[0].body.body
                );
                updateSettingHits++;
              }
            },
            ClassPrivateMethod(path) {
              const methodName = path.node.key.id.name;
              if (methodName === "translateAndStore") {
                path.traverse({
                  VariableDeclarator(declPath) {
                    if (!t.isIdentifier(declPath.node.id, { name: "updateSubtitleTranslation" })) return;
                    if (!t.isArrowFunctionExpression(declPath.node.init) || !t.isBlockStatement(declPath.node.init.body)) {
                      return;
                    }
                    declPath.node.init.body.body.push(
                      ...parseClassMembers(`
                        #__upsertCue(subtitle) {
                          globalThis.kissPlayer?.upsertCue?.(subtitle, this.#setting);
                        }
                      `)[0].body.body
                    );
                    translateUpdateHits++;
                  },
                });
                return;
              }
              if (methodName !== "updateCaptionDisplay") return;
              path.node.body = parseMethodBody(`
                const subs = this.#formattedSubtitles;
                const now = (this.#videoEl?.currentTime || 0) * 1000;
                let nextBoundaryMs = null;
                if (subtitle) {
                  nextBoundaryMs = subtitle.end;
                  const next = subs[this.#currentSubtitleIndex + 1];
                  if (next && next.start < nextBoundaryMs && next.start > now) {
                    nextBoundaryMs = next.start;
                  }
                } else if (subs.length) {
                  let lo = 0;
                  let hi = subs.length - 1;
                  let found = -1;
                  while (lo <= hi) {
                    const mid = (lo + hi) >>> 1;
                    if (subs[mid].start > now) {
                      found = mid;
                      hi = mid - 1;
                    } else {
                      lo = mid + 1;
                    }
                  }
                  if (found !== -1) nextBoundaryMs = subs[found].start;
                }
                globalThis.kissPlayer?.showCaption(
                  this.#isAdPlaying ? null : subtitle,
                  this.#setting,
                  nextBoundaryMs
                );
              `);
              updateDisplayHits++;
            },
          });

          assertExact(this.name, "constructor hover lookup guard", hoverInitHits, 1);
          assertExact(this.name, "start method", startHits, 1);
          assertExact(this.name, "#createCaptionWindow() call", createWindowHits, 1);
          assertExact(this.name, "destroy method", destroyHits, 1);
          assertExact(this.name, "appendSubtitles cue sync", appendHits, 1);
          assertExact(this.name, "updateSetting display sync", updateSettingHits, 1);
          assertExact(this.name, "updateSubtitleTranslation cue sync", translateUpdateHits, 1);
          assertExact(this.name, "#updateCaptionDisplay method", updateDisplayHits, 1);
        });
      },
    },
    {
      name: "subtitle/Menus.js",
      filter: /[\\/]subtitle[\\/]Menus\.js$/,
      loader: "jsx",
      apply(code) {
        const removedSwitches = ["blurTranslation", "skipAd"];
        const removedSet = new Set(removedSwitches);
        return transform(this.name, code, (ast) => {
          const matched = new Set();
          traverse(ast, {
            JSXElement(path) {
              const opening = path.node.openingElement;
              if (!t.isJSXIdentifier(opening.name, { name: "Switch" })) return;
              const propName = getJsxStringAttr(opening, "name", t);
              if (propName && removedSet.has(propName)) {
                matched.add(propName);
                path.remove();
              }
            },
          });
          assertSetMatched(this.name, "removed Switch controls", matched, removedSwitches);
        });
      },
    },
    {
      name: "subtitle/YouTubeSubtitleList.js",
      filter: /[\\/]subtitle[\\/]YouTubeSubtitleList\.js$/,
      loader: "jsx",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let vocabTabHits = 0;
          let summaryParamsHits = 0;
          traverse(ast, {
            CallExpression(path) {
              const { callee, arguments: args } = path.node;
              if (
                t.isMemberExpression(callee) &&
                t.isIdentifier(callee.object, { name: "tabHeader" }) &&
                t.isIdentifier(callee.property, { name: "append" })
              ) {
                const nextArgs = args.filter((arg) => !t.isIdentifier(arg, { name: "vocabularyTab" }));
                if (nextArgs.length !== args.length) {
                  path.node.arguments = nextArgs;
                  vocabTabHits++;
                }
              }
            },
            VariableDeclaration(path) {
              if (path.node.declarations.length !== 1) return;
              const decl = path.node.declarations[0];
              if (!t.isIdentifier(decl.id, { name: "params" })) return;
              const init = decl.init;
              if (
                !t.isCallExpression(init) ||
                !t.isMemberExpression(init.callee) ||
                !t.isThisExpression(init.callee.object) ||
                !t.isIdentifier(init.callee.property, { name: "_getSummaryParams" })
              ) {
                return;
              }
              path.insertAfter(
                parseStmts(`
                  Object.assign(params, await globalThis.kissPlayer.metadata(params.videoId));
                  if (!this.container?.isConnected || params.videoId !== this._getVideoId() || this._isSummarizing) return;
                `)
              );
              summaryParamsHits++;
            },
          });
          assertExact(this.name, "tabHeader.append vocabularyTab removal", vocabTabHits, 1);
          assertMin(this.name, "_getSummaryParams metadata enrichment", summaryParamsHits, 2);
        });
      },
    },
    {
      name: "subtitle/YouTubeCaptionProvider.js",
      filter: /[\\/]subtitle[\\/]YouTubeCaptionProvider\.js$/,
      loader: "jsx",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let contextHits = 0;
          let contextDescHits = 0;
          let hoverLookupHits = 0;
          let listSetHits = 0;
          let listInitHits = 0;
          let activeTrackHits = 0;
          let classHits = 0;
          let initializerHits = 0;

          const extraMembers = parseClassMembers(`
            #listOriginals = new WeakMap();

            #listSubtitles() {
              if (this.#asr?.active || this.#progressed >= 100 || !this.#flatEvents.length) return this.#subtitles;
              if (!this.#listOriginals.has(this.#flatEvents)) {
                this.#listOriginals.set(this.#flatEvents, formatSubtitles(this.#flatEvents, this.#fromLang));
              }
              let i = 0;
              const pending = this.#listOriginals.get(this.#flatEvents).filter(({ start, end }) => {
                while (this.#subtitles[i]?.end <= start) i++;
                return !this.#subtitles[i] || this.#subtitles[i].start >= end;
              });
              return [...this.#subtitles, ...pending].sort((a, b) => a.start - b.start);
            }

            applyOptions(nextSetting) {
              if (this.#disposed || !nextSetting) return;
              const prev = this.#setting;
              const nextTransApis = nextSetting.transApis || [];
              const keepRuntimeApi =
                this.#hasRuntimeApiOverride &&
                nextTransApis.some((api) => api.apiSlug === prev.apiSlug && !api.isDisabled);
              const effectiveApiSlug = keepRuntimeApi ? prev.apiSlug : nextSetting.apiSlug;
              const effectiveApiSetting =
                nextTransApis.find((api) => api.apiSlug === effectiveApiSlug && !api.isDisabled) ||
                nextSetting.apiSetting;
              const effectiveTermsList = this.#hasRuntimeApiOverride
                ? prev.termsList || []
                : [...(nextSetting.termsList || [])];
              const effectiveAutoTranslate =
                prev.autoTranslate === this.#defaultAutoTranslate
                  ? nextSetting.autoTranslate ?? true
                  : prev.autoTranslate;

              const prevApiSignature = JSON.stringify(prev.apiSetting || null);
              const nextApiSignature = JSON.stringify(effectiveApiSetting || null);
              const prevPromptsSignature = JSON.stringify(prev.prompts || []);
              const nextPromptsSignature = JSON.stringify(nextSetting.prompts || []);
              const prevTermsSignature = JSON.stringify(prev.termsList || []);
              const nextTermsSignature = JSON.stringify(effectiveTermsList);

              const apiChanged = prev.apiSlug !== effectiveApiSlug || prevApiSignature !== nextApiSignature;
              const segChanged =
                prev.segSlug !== nextSetting.segSlug ||
                prev.segPromptMode !== nextSetting.segPromptMode ||
                prev.segPromptSlug !== nextSetting.segPromptSlug ||
                prev.useAlgorithmBreaker !== nextSetting.useAlgorithmBreaker ||
                prev.chunkLength !== nextSetting.chunkLength ||
                prev.longSentenceThreshold !== nextSetting.longSentenceThreshold ||
                prev.forceSubtitleRetranslate !== nextSetting.forceSubtitleRetranslate;
              const contextChanged = prev.aiContextSlug !== nextSetting.aiContextSlug;
              const translationChanged =
                prev.toLang !== nextSetting.toLang ||
                prev.promptSlug !== nextSetting.promptSlug ||
                prev.translateVariants !== nextSetting.translateVariants ||
                prev.parseLatex !== nextSetting.parseLatex ||
                prevPromptsSignature !== nextPromptsSignature;
              const termsChanged = prevTermsSignature !== nextTermsSignature;
              const autoTranslateChanged = prev.autoTranslate !== effectiveAutoTranslate;
              const hideButtonChanged = prev.hideSubtitleButton !== nextSetting.hideSubtitleButton;
              const uiLangChanged = prev.uiLang !== nextSetting.uiLang;

              this.#defaultAutoTranslate = nextSetting.autoTranslate ?? true;
              this.#defaultTermsList = [...(nextSetting.termsList || [])];
              if (!keepRuntimeApi) this.#hasRuntimeApiOverride = false;

              this.#setting = {
                ...prev,
                ...nextSetting,
                apiSlug: effectiveApiSlug,
                apiSetting: effectiveApiSetting,
                termsList: effectiveTermsList,
                autoTranslate: effectiveAutoTranslate,
                onSubtitlePositionChange: prev.onSubtitlePositionChange,
              };

              if (uiLangChanged) {
                this.#i18n = newI18n(this.#setting.uiLang || "zh");
              }

              this.#managerInstance?.updateSetting({
                isBilingual: this.#setting.isBilingual,
                displayOrder: this.#setting.displayOrder,
                preTrans: this.#setting.preTrans,
                throttleTrans: this.#setting.throttleTrans,
                transApis: this.#setting.transApis,
                prompts: this.#setting.prompts,
                parseLatex: this.#setting.parseLatex,
                translateVariants: this.#setting.translateVariants,
                apiSlug: this.#setting.apiSlug,
                apiSetting: this.#setting.apiSetting,
              });

              if (this.#setting.showLoadNotification === false) {
                this.#playerUi.hideNotification();
              }
              if (hideButtonChanged) {
                if (this.#setting.hideSubtitleButton === true) {
                  this.#playerUi.removeToggleButton();
                } else {
                  this.#playerUi.injectToggleButton(document.querySelector(CONTROLS_SELECTOR));
                }
              }
              if (this.#subtitleListOverride === null) {
                const shouldShowList = isSubtitleModeEnabled(this.#setting.showList, this.#setting.enhanceMode);
                if (shouldShowList) {
                  this.#ensureSubtitleList();
                } else if (this.#subtitleListManager) {
                  this.#subtitleListManager.destroy();
                  this.#subtitleListManager = null;
                }
              }
              this.#playerUi.updateMenuProps();

              if (autoTranslateChanged) {
                this.#toggleTranslation();
                return;
              }
              if (contextChanged || apiChanged || segChanged || translationChanged || termsChanged) {
                this.#nativeCaptionSnapshot = null;
                this.#invalidateTerminology();
                if (contextChanged) {
                  void this.#reProcessEventsWithContext();
                } else {
                  void this.#restartWithTerminology(prev.apiSlug);
                }
              }
            }
          `);

          const contextGuardStmts = parseClassMembers(`
            async #__ctxGuard(videoId, processingVersion, docInfo) {
              const details = await globalThis.kissPlayer.metadata(videoId);
              if (this.#isStaleProcessing(processingVersion) || videoId !== this.#videoId) return;
              Object.assign(docInfo, details);
            }
          `)[0].body.body;

          const activeTrackRefreshStmt = parseClassMembers(`
            #__refreshList() {
              this.#subtitleListManager?.setBilingualSubtitles(this.#listSubtitles(), this.#progressed);
            }
          `)[0].body.body[0];

          const listSubtitlesCallExpr = parseClassMembers(`
            #__listCall() {
              return this.#listSubtitles();
            }
          `)[0].body.body[0].argument;

          traverse(ast, {
            ClassDeclaration(classPath) {
              if (!t.isIdentifier(classPath.node.id, { name: "YouTubeCaptionProvider" })) return;
              classHits++;

              classPath.traverse({
                ClassPrivateMethod(methodPath) {
                  if (methodPath.node.key.id.name === "enrichDocInfoWithAI") {
                    methodPath.traverse({
                      CallExpression(callPath) {
                        if (!t.isIdentifier(callPath.node.callee, { name: "apiSummarizeContext" })) return;
                        const stmtPath = callPath.findParent((p) => p.isStatement());
                        if (!stmtPath) return;
                        stmtPath.insertBefore(contextGuardStmts.map((node) => t.cloneNode(node, true)));
                        contextHits++;

                        const arg = callPath.node.arguments[0];
                        if (t.isObjectExpression(arg)) {
                          const descProp = arg.properties.find(
                            (prop) => t.isObjectProperty(prop) && t.isIdentifier(prop.key, { name: "description" })
                          );
                          if (descProp) {
                            descProp.value = t.logicalExpression(
                              "||",
                              parseExpr("details.description"),
                              descProp.value
                            );
                            contextDescHits++;
                          }
                        }
                      },
                    });
                  } else if (methodPath.node.key.id.name === "ensureSubtitleList") {
                    methodPath.traverse({
                      ObjectProperty(propPath) {
                        if (!t.isIdentifier(propPath.node.key, { name: "enableHoverLookup" })) return;
                        propPath.node.value = t.booleanLiteral(false);
                        hoverLookupHits++;
                      },
                    });
                  }
                },
                ExpressionStatement(stmtPath) {
                  const expr = stmtPath.node.expression;
                  if (
                    t.isAssignmentExpression(expr, { operator: "=" }) &&
                    isThisPrivateMember(expr.left, "activeTrackKey", t) &&
                    t.isIdentifier(expr.right, { name: "trackKey" })
                  ) {
                    stmtPath.insertAfter(t.cloneNode(activeTrackRefreshStmt, true));
                    activeTrackHits++;
                  }
                },
                "CallExpression|OptionalCallExpression"(callPath) {
                  const callee = callPath.node.callee;
                  if (
                    !(t.isMemberExpression(callee) || t.isOptionalMemberExpression(callee)) ||
                    !isThisPrivateMember(callee.object, "subtitleListManager", t) ||
                    !t.isIdentifier(callee.property)
                  ) {
                    return;
                  }
                  const methodName = callee.property.name;
                  if (methodName !== "setBilingualSubtitles" && methodName !== "initialize") return;
                  const firstArg = callPath.node.arguments[0];
                  if (!isThisPrivateMember(firstArg, "subtitles", t)) return;
                  callPath.node.arguments[0] = t.cloneNode(listSubtitlesCallExpr, true);
                  if (methodName === "setBilingualSubtitles") listSetHits++;
                  else listInitHits++;
                },
              });
              classPath.node.body.body.push(...extraMembers);
            },
            VariableDeclarator(declPath) {
              if (!t.isIdentifier(declPath.node.id, { name: "YouTubeInitializer" })) return;
              declPath.node.init = parseExpr(`(() => {
                let current = null;
                return async (setting) => {
                  if (current) return current;
                  logger.child("subtitle").debug("Bilingual Subtitle Extension: Initializing...");
                  const provider = new YouTubeCaptionProvider(setting);
                  current = provider;
                  const originalDestroy = provider.destroy.bind(provider);
                  provider.destroy = () => {
                    if (current === provider) current = null;
                    globalThis.kissPlayer?.bindProvider?.(null);
                    return originalDestroy();
                  };
                  globalThis.kissPlayer?.bindProvider?.(provider);
                  provider.initialize();
                  return provider;
                };
              })()`);
              initializerHits++;
            },
          });

          assertExact(this.name, "YouTubeCaptionProvider class", classHits, 1);
          assertExact(this.name, "apiSummarizeContext metadata guard", contextHits, 1);
          assertExact(this.name, "apiSummarizeContext description override", contextDescHits, 1);
          assertExact(this.name, "enableHoverLookup override", hoverLookupHits, 1);
          assertMin(this.name, "setBilingualSubtitles(#listSubtitles)", listSetHits, 1);
          assertExact(this.name, "subtitleListManager.initialize(#listSubtitles)", listInitHits, 1);
          assertExact(this.name, "#activeTrackKey list refresh", activeTrackHits, 1);
          assertExact(this.name, "YouTubeInitializer lifecycle hook", initializerHits, 1);
        });
      },
    },
    {
      name: "subtitle/subtitle.js",
      filter: /[\\/]subtitle[\\/]subtitle\.js$/,
      loader: "js",
      apply(code) {
        return transform(this.name, code, (ast) => {
          let hits = 0;
          traverse(ast, {
            FunctionDeclaration(fnPath) {
              if (!t.isIdentifier(fnPath.node.id, { name: "runSubtitle" })) return;
              fnPath.traverse({
                ExpressionStatement(stmtPath) {
                  const expr = stmtPath.node.expression;
                  if (t.isCallExpression(expr) && t.isIdentifier(expr.callee, { name: "injectJs" })) {
                    stmtPath.remove();
                    hits++;
                  }
                },
              });
            },
          });
          assertExact(this.name, "injectJs call removal", hits, 1);
        });
      },
    },
  ];
}
