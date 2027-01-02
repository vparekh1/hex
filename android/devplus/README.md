# Hex Dev Plus for Android

This fork builds an independent ARM64 debug APK on pushes to the dev-plus branch. The application ID is `ly.anoma.hex.devplus`. It can coexist with Hex Dev, Hex Preview and the Play build. Push and nightly builds use the same persistent signing certificate. Export any settings or vocabulary you want to keep before replacing the old temporary-key Dev Plus build. Subsequent builds signed with this certificate install in place.

## Set up the signing identity once

On your Linux computer, use GitHub CLI, keytool, OpenSSL and GNU coreutils. Run `bash scripts/setup-hex-dev-plus.sh` from the dev branch. The script authenticates to GitHub, creates a dedicated PKCS12 signing key in `~/.config/hex-dev-plus/`, saves its signing bundle in the repository's HEX_DEV_PLUS_SIGNING Actions secret, and requests the first build. Keep an encrypted backup of the entire local directory. The private key and its password must stay out of the repository. Only trusted maintainers should be able to change workflows.

The signing runner checks the Android package and certificate. The first successful signed build pins the certificate SHA-256 in hex-builds/hex-dev-plus-latest.json. A missing secret, a different certificate or a stale version code prevents publishing a replacement. Re-run the script with the original local backup if the secret needs restoring. Install the final Hex-Dev-Plus.apk artifact. The intermediate candidate.bin and local Gradle builds use temporary keys.

## Update Dev Plus

Install the first signed APK from the [Dev Plus prereleases](https://github.com/vparekh1/hex/releases). Both pushes and changed nightly builds publish a new APK. The workflow checks the release asset against the isolated signing job's artifact before updating the feed.

Turn on **Settings → Labs → Dev Plus updates** to check GitHub about every six hours and automatically download on unmetered networks. Android schedules background work and may defer it to save power. Opening Hex also checks when due. **Check for updates** works with the switch off. **Download** uses your current connection, including mobile data. On Home or in Labs, tap **Install**. If Android asks, allow installs from Hex Dev Plus, go back and tap **Install** again. Confirm the system installer. The Play and Preview builds do not use this updater.

Hex verifies SHA-256, the exact app package and version, a higher version code and the installed signing certificate before staging an APK and again before opening the installer. Downloads stay in private, evictable storage. No GitHub account or token is required for public prereleases.

## Personalize English typing

In **Settings → Labs → English typing**, enable **Learn my writing style** for personal predictions. This works with the default keyboard. To also use the on-device 38M model, enable **Smart context autocorrect** and **Neural next words**. **Learn repeated corrections** is independent and remembers spelling fixes. All these options start off.

Hex counts single words and sequences of up to four words you finish typing, choose or swipe. For example, repeatedly typing “Jai Shri Krishna” teaches the strip to offer “Shri” after “Jai” and “Krishna” after “Jai Shri”. Explicit corrections get extra weight. The strongest recent choices help resolve close taps and swipes. Undoing a swipe removes its contribution. The keyboard ignores clipboard pastes, unselected suggestions, private fields and text from other applications when collecting sequences.

The existing journal keeps up to 100,000 aggregate entries on this phone, encrypted with an Android Keystore key and excluded from backup. Each stores a short phrase or word, a weight and the day last used. Common sequences may reveal private information. Relevance halves every 30 days without use. **Typing insights** lets you search, review, forget a word or phrase including longer matches, or clear writing style. Switching off writing style erases this history and keeps the separate correction pairs and Android dictionary.

For voice, enable **Labs → Voice personalization → Use typing hints for dictation**. Parakeet on NPU can then use distinctive spellings and repeated phrases. **Words in the field** adds the current draft and helps carry phrases between speech sections. Enable **Learn voice corrections** and expand **Voice corrections** to disable or forget individual fixes. Correct a letter and number spelling such as “S one” to “S1” in the field within a minute of keyboard dictation. Hex learns a matching join after one edit and applies it from the next dictation, including when cleanup expands the code. Ordinary substitutions still require two consistent corrections. The tracker handles up to 400 words and skips private fields and translations.

## Try smart context autocorrect

Turn on **Settings → Labs → English typing → Smart context autocorrect** and leave autocorrect on. This experiment is off by default. It applies to taps and swipes in ordinary text and message fields. It does not change dictation cleanup. Passwords, email addresses, URLs, fields that disallow suggestions or learning and layouts without a typing model are excluded.

With smart context enabled, the English keyboard offers up to three alternatives for the **current word** after a swipe or a 100 ms pause in typing. The 38M model scores plausible matches using the text before that word. The strongest suggestion is in the center. A pending automatic correction keeps its place, and personal words, contact spellings and shortcuts stay protected. A full row of three takes precedence over the emoji slot. Tapping an alternative replaces the current word. By default, Space keeps the usual correction rules and the next-word suggestions use the word-pair dictionary.

Under **Smart context autocorrect**, three independent English options start off.

- **Neural next words** refreshes the three slots after Space when the on-device model finishes. It checks whole words against the English dictionary, filters restricted suggestions and falls back to word pairs. A new line keeps the usual starters.
- **Reconsider the previous word** checks alternate readings of its taps, including a missing apostrophe, after you finish the following word with Space. The editor must still match. Backspace undoes the pair and keeps it unchanged for this session.
- **Live English autocorrect** reads spatial taps using the existing prediction for the word. After a brief pause the field can show the likelier spelling. Tap the left slot to keep the original or press Backspace to restore it and continue typing.

**Learn repeated corrections** in **Labs → English typing** separately opts in to learning English corrections. Pick a suggestion or erase and retype a slip before Space. Two consistent fixes can change an unknown word on Space. Real words get suggestions. Up to 200 spelling pairs and counts, including declines and undos, are encrypted with Android Keystore. No sentences or surrounding words are saved. **Keyboard → Typing insights** shows counts and lets you review, edit or forget pairs. Disabling the journal clears it. The existing **Rejected corrections** list separately controls blocked autocorrections.

**Use typing hints for dictation** under **Labs → Voice personalization** is independently off by default. It lets English keyboard dictation use your Android personal dictionary and consistent corrections made at least twice in the enabled typing journal. The journal contributes only the corrected spelling. Shortcut expansions are excluded. Both CPU recognizers keep their limit of 16 extra typing hints within 192 characters. Translation, automatic selection among multiple languages, passwords, incognito and other fields that disallow context are excluded. Disabling this switch keeps your dictionary and journal.

**Transcribe audio or video** in **Labs → Keyboard tools and media** adds a music note to the toolbar next to GIF. It also works with the GIF keyboard off. Open a text field, tap the note and choose a local recording up to 30 minutes long in Android’s file picker. Hex transcribes the first audio track on this device, using your current dictation language, cleanup mode and style. Audio format support depends on Android’s installed codecs. The keyboard shows progress with a spinner. Tap ✕ to cancel.

Hex inserts the transcript once at the original selection. If the picker changed editors and Hex can’t verify the destination, return to the same app and tap the waiting dictation within two minutes. Password fields and GIF search do not accept file imports. No microphone, library-wide file access or permanent file grant is needed. Hex keeps the selected media out of its clipboard and history.

**GIF keyboard** in **Labs → Keyboard tools and media** adds **GIF** to the toolbar beside Settings, before the double down chevron that opens the Hex menu. GIFs are also available from emoji and the menu. Tap the search field to use the regular Hex keyboard, including swipe and dictation. The query has its own cursor and does not train typing history. Tap the magnifying glass or the Search key to submit, or Back to discard your edits. Search the included offline reactions or import animated GIFs from the system document picker. The picker copies the selected GIFs and filenames into private app storage. Manage them under **My GIFs**. Hold a reaction to save or unsave it and tap to insert in an app accepting GIF content. If the field only supports text, the panel offers to copy a GIF instead. The offline library works without a connection.

**Tenor GIFs** starts off. Enable it in Labs or from the Tenor tab in GIFs. Opening GIFs now shows featured results. Tap **Search Tenor GIFs**, enter a phrase and submit it. Tenor receives the submitted search and requests for pages and images, including your IP address. Hex only sends the query you submit, which can include words you dictate into search. It does not include your chat draft or send partial queries. **Offline** switches back to local search. Disabling Tenor stops online browsing. GIFs you send or save stay available offline in Recent (16) or Saved (64). Hex removes discarded downloads when you reopen the panel.

Hex reads Tenor’s public pages. Results can differ from Gboard and a site change may temporarily break online search. To check availability, run `bash android/devplus/smoke/tenor.sh` with Kotlin and Java installed. It checks the featured page and a fixed “happy dance” query, then fetches the first preview and full GIF for each.

Choose **English swipe context** under Smart context autocorrect. Light, Balanced (default) and Strong give progressively more weight to recent words when the finger path is ambiguous. All three allow a highly likely word to overtake a rare reading that has no whole-word score. Personal words, tap correction and non-English layouts keep their existing behavior.

**Swipe contact names** is optional and off by default under Smart context autocorrect. With Android Contacts permission, the English keyboard reads only structured given and family names on a background thread and holds an index in memory. It adds swipe candidates after person cues such as “call”, “I met” and “thanks,”. Swipe a given name and then its matching surname separately. Supported names use English letter paths, preserving accents and punctuation in the result. No contacts are copied into the personal dictionary or used to train a model. Turn the switch off to clear the index. You can also revoke Contacts in Android settings.

The Dev Plus build bundles about 72 MiB from the [iPhone HexTypingLM 38M release](https://github.com/anomalyco/hex/releases/tag/ios-typing-lm-v1). Preparation verifies the archive SHA-256 before packing the FP16 tensors and byte-level tokenizer. The model runs locally. No input is written to disk or sent to a server by the neural scorer. It looks at up to 96 characters from this line, keeping the last 31 tokens plus the start token. The worker drops context when you change fields or hide the keyboard.

On the **English layout** on Snapdragon 8 Elite Gen 5 (SM8850), Hex defaults to one worker for one to three new tokens and up to four threads with ARM widening FP16 multiply-add instructions for four or more. It counts the tokens left after reusing the common prefix. On a Find X9 Ultra, the single-token median was 3.6 ms standard versus 4.2 ms parallel. Switching sentences took 14.0 ms standard versus 10.7 ms parallel. Four tokens fill one native tile. The two- and three-token cases are estimates. The worker reuses helper threads between predictions. The original FP16 weights stay unchanged. The projections round their inputs to FP16 and accumulate in FP32. Attention, normalization and softmax stay in full precision. The final layer computes only the last output while still caching keys and values for every position. The GPU stays available for S1-mini. Other processors and layouts use the original decoder. If the instructions are unavailable or a calculation fails, Hex retries with the standard model and a fresh cache.

If a prediction is late, absent or for different text, Hex uses its ordinary decoder. The model reranks plausible words from taps and swipes. The separate **Reconsider the previous word** option can revise the preceding word with right-hand context.

To compare on your phone, use the same layout and autocorrect settings in both runs. Alternate the switch off and on. Try tapping “The dog wagged its rail” with the R near T, then with R centered. Check ordinary names, custom words, gesture previews and backspace undo. Test both a newly opened keyboard and one that has been in use for several sentences. Device speed and correction rates require a phone benchmark.

## Remove a personal word

Type or swipe the saved word and hold it in the suggestion strip. Tap the removal message to confirm, or use the × to cancel. A saved word keeps the left slot so you can reach it even when all three suggestions would otherwise be alternatives. Removing the word deletes the matching Android personal dictionary entry for the displayed locale, affecting other keyboards that use that dictionary. It leaves the current text alone. Built-in words, imported-only words, contacts and shortcuts cannot be deleted this way. A separate remembered rejection can still prevent a correction.

## Review rejected autocorrections

Open **Settings → Keyboard → Rejected corrections**. The list groups explicit autocorrection undos by language and spelling pair. One undo keeps the current spelling. Two stop that correction in future. **Restore** removes the count for that pair. **Restore all corrections** asks for confirmation. Neither changes the Android personal dictionary or touch learning.

Enable **Save rejected spellings** on the review page to see both words for future undos. This is off by default. Hex stores only the count and a fingerprint by default. When enabled, the words, language and time of the latest rejection are encrypted on this device with an Android Keystore key. Turning it off removes the encrypted labels. Passwords and fields that forbid learning are excluded. Entries without a readable label still appear with their count. For an earlier English rejection, enter both spellings in the lookup fields to find and restore just that pair.

## Clipboard history

With **Settings → Labs → Clipboard and screenshots → Clipboard history** on, open **Hex menu → Clipboard** for copied text. If Android skips a notification while Hex is hidden, opening the keyboard checks the most recent system copy. Only a new timestamped item from the last hour can be recovered. Copied text works independently of image permissions and **Offer what I just copied**. The newest 20 items last an hour unless pinned. Turning history off clears everything, including pins and permission to save private copies.

Enable **Include private copies** to keep newly copied Hex diagnostics and dictations, plus text marked sensitive by an app or copied while a password or no-learning field is active. Hex inspects clipboard copies only. It never reads a password out of the field. An app can omit the sensitive flag, so unmarked passwords copied outside private fields can appear as ordinary text.

Sensitive entries are encrypted on this phone, excluded from backup and shown as dots in history and paste suggestions. The dots reveal text length. History previews stop at 1,024 characters. In a password field the newest text suggestion is masked even for ordinary text. TalkBack announces the copy time. Hex skips link, code and email extraction for these entries. Tap to paste the full original into the active editor, including a password field via **Hex menu → Clipboard**. Anyone who has access to the unlocked phone can paste it. A destination such as chat may show the pasted text in full.

Hold to pin or delete. Pinned entries can outlast the Android clipboard and the source app’s automatic clearing. Turning off **Include private copies** deletes masked entries, including pins. It leaves ordinary copies, including unmarked Hex reports and dictations. Text clips are limited to 100,000 characters. Image and screenshot settings remain separate.

## Paste pictures

In **Settings → Labs → Clipboard and screenshots**, turn on **Clipboard history**, then **Clipboard images**. Copy an image in another app. In a field that accepts that image format, tap the thumbnail or **Paste image** in the idle strip. The offer lasts two minutes. In **Hex menu → Clipboard**, hold a picture to pin or delete it. Unpinned items disappear after an hour. The limits of 20 recent items and 20 pins include both text and images. Disabling image history removes the stored images, including pins.

Hex needs a readable Android image clip. A copied link stays a link. Hex skips copies flagged sensitive, password and no-learning fields, files over 12 MiB, and images over 64 megapixels. Images stay in private storage excluded from backup. An explicit tap grants the receiving app access to one image. No gallery permission is needed to paste a copied picture.

**Suggest screenshots** offers a new screenshot for two minutes in the idle strip of a compatible editor. For later pasting, enable **Save screenshots to Clipboard** under **Labs → Clipboard and screenshots** after enabling **Clipboard history** and **Clipboard images**. These two screenshot settings work independently and are off by default. Both need full photo access to find new screenshots in the standard Android and ColorOS screenshot folders.

Hex saves a private copy of each new screenshot, even while the keyboard is hidden. If Android stops the keyboard service, Hex checks for missed captures when it restarts. Only screenshots taken after opt-in within the last hour qualify. The same history limits, file size limits and pin controls apply. Hex skips password and no-learning fields. Images saved automatically are kept out of the system clipboard. Deleting a gallery image leaves the saved copy intact, and deleting the copy leaves the original in your gallery. Disabling automatic saving stops future imports. Disable **Clipboard images** to delete all stored images and pins.

## Try Parakeet on Hexagon

On Snapdragon 8 Elite Gen 5 (SM8850), open **Settings → Labs → Dictation** and keep **Faster English dictation** enabled and downloaded. The 110M CPU model is the fallback. Set the dictation language to **English**. Translation and automatic selection among multiple languages continue to use the standard speech engine.

1. Under **Parakeet on NPU**, download NVIDIA Parakeet TDT 0.6B v3. The pinned Qualcomm AI Hub Models 0.70.0 ONNX archive is 2.27 GB. Allow 7 GB of free space for installation. Keep Hex open on Wi-Fi.
2. Turn on **Parakeet on NPU**. Allow up to four minutes. Hex reopens the compiled encoder and checks the built-in 11-second clip for both phrases, including “not”. The result shows audio preparation plus NPU encoding and CPU decoding separately. It excludes loading, cleanup and insertion.
3. Dictate normally. **Labs → Diagnostics → Last dictation** reports the actual engine used for the last section. Compare **text inserted** for the total wait from Stop. The existing CPU speed test stays unchanged.
4. Turn the switch off to return to Faster English on CPU. **Remove** deletes the optional model and compiled files. If you leave Parakeet on, Hex keeps that choice and the compiled encoder in private storage across APK updates.

On the first upgrade from build 33, open Hex to let it rebuild and check the encoder from the installed model. The keyboard can also start this check. Hex repeats it if the encoder is missing or the model, runtime or firmware changes. Faster English handles new recordings until the check passes. If the check fails, Labs shows the CPU fallback. Switch Parakeet off and on to retry. If an older build already turned Parakeet off, turn it on once to opt back in.

A separate local service runs the large acoustic encoder through ONNX Runtime QNN on Hexagon v81 with CPU fallback disabled for this graph. The smaller recurrent decoder and joint network run directly on the CPU from the same 0.6B download. Feature extraction and token selection also run on the CPU. The service drops its sessions after 90 seconds idle. An unavailable driver, lost service or timeout returns dictation to the CPU. A blank decode retries the same in-memory audio on the CPU. No recording is saved. The decoder follows multi-token words and phrases such as “Jai Shri Krishna” and gives stronger boosts as more of a phrase matches. It only adjusts close calls between speech tokens and leaves silence alone. Custom spelling and word replacement rules still apply after recognition.

For English dictation, Parakeet ranks up to **256 hints** at the start of each section on this phone. Your custom vocabulary, enabled **Learn voice corrections** entries and the following optional sources share the limit. Each can contribute independently. In **Labs → Voice personalization** choose the sources you want.

- **Use typing hints for dictation** also lets Parakeet use up to 64 recent distinct words typed or swiped in this field. A single use helps rank other hints. Repeated spellings can become hints themselves. The counts clear when the keyboard leaves the field.
- **Dictate contact names** needs Contacts permission, independently of swipe. Only given and family names are read. A recent mention of a first name can bring the full name higher in the list.
- **Words in the field** uses the active draft at the start of dictation and the preceding speech section as you speak. Hex cannot read other participants’ messages through this option.

More frequent corrections, recently typed terms and matches across sources get more weight. Only selected spellings go to the local speech service. Hints do not train the model or force replacements.

Parakeet uses a 13-second buffer. After six seconds a sustained pause of 960 ms can close a section early. Otherwise Hex prefers the middle of a quiet gap near the end of the buffer, then the lowest-energy group of frames. This reduces cuts inside softly spoken words. Continuous speech can still cross a boundary. S1-mini acceleration is selected independently. The NPU switch starts off. Only Dev Plus includes the pinned v81 libraries and ONNX Runtime. The model is [NVIDIA Parakeet TDT 0.6B v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) (CC BY 4.0) converted by [Qualcomm AI Hub](https://aihub.qualcomm.com/models/parakeet_tdt).

For a Linux host check of the real model and Android decoder, run `bash android/devplus/smoke/parakeet.sh` with Kotlin and JDK 21 installed. This uses a temporary download and runs the three graphs on the host CPU. Hex verifies the NPU separately on the phone.

## Choose a cleanup mode

In Hex Dev Plus, open Settings → Dictation, enable **Clean up what I say** and tap **Keyboard cleanup**. You can also choose **Cleanup mode** from the keyboard menu. The keyboard shortcut turns on cleanup. Select English and a style other than Verbatim. Only English keyboard dictation uses the added models. Verbatim, translation, other languages and non-keyboard recording retain their existing behavior.

* **Standard** uses the normal Android rules.
* **Smart** is the default for existing installs. The bundled CleanupTagger v3.1 runs offline on a worker after replacements and vocabulary. If it fails or takes over 2.2 seconds, the Android rules take over.
* **Intelligent** uses rolling English cleanup with S1-mini by Superwhisper. **Run Smart before Intelligent** is on by default. Turn it off to send the recognized words directly to S1-mini after replacements and spelling. It uses a modified version of the [iPhone transcript checks](https://github.com/anomalyco/hex/blob/dc0f6c070a47845aab6227d022f90033c709c3d2/ios/HEXMobile/TranscriptCleanup.swift).
* **Rambler** sends the full draft through Smart and then S1-mini after Stop, with more room to shorten the wording. It can trim adjacent identical sentences of at least four words after punctuation. It leaves similar phrases alone. Both modes check negatives, extra pronouns, new words, word overlap, excessive length, conversational openings, assistant preambles and empty, incomplete or control-marker output. S1-mini can change numeric text, final question marks and introductory colons. “Meet at two” can become “Meet at 2”. Hex does not verify that the value or a name stayed the same. Review important details before sending. The model may preserve repetition and does not reliably summarize long passages.

In **Intelligent** and **Rambler**, S1-mini follows the keyboard’s **Style** selection. **Polished** uses semi-formal prose, **Casual** uses semi-casual prose and **Notes** uses semi-formal lists. All three use general context. **Verbatim** skips cleanup.

After successful insertion, the keyboard shows **Undo dictation**. **Labs → Diagnostics → Last dictation** lists fallback reasons across sections without including dictated text. Recording limits, missing audio and errors still appear on the keyboard.

For the last two modes, tap **Download** in Dictation once. This fetches the [623 MB Q6_K conversion](https://github.com/tjmehta/s1-mini-gguf-q6k/releases/tag/v1) of [S1-mini by Superwhisper](https://huggingface.co/superwhisper/s1-mini) (Apache 2.0 with a naming term). The app verifies the file size and SHA-256 and stores the model privately outside backups. Keep Settings open during download. A partial download can be resumed or deleted. Inference stays on device. Opening the updated app removes the retired 1.7B weights and partial file. The saved cleanup mode stays selected and uses Smart until the new download finishes. CPU is the default even on devices that had verified Vulkan with the old model.

The keyboard preloads weights while recording. S1-mini has 2,048 context tokens, up to 1,024 generated tokens and a maximum 12-second rewrite budget per backend per section on Android. The shorter deadline below applies after Stop for English Intelligent mode. Missing weights, low memory, overly long input, timeout or a rejected rewrite leave the Smart result intact, or retain the recognized text with Smart turned off. The keyboard then applies your style and vocabulary. The S1-mini worker releases the model after a minute of inactivity. The settings row shows the last S1-mini result status without any transcript.

## Long dictation

Dev Plus records up to 30 minutes. Speech recognition continues during recording. The keyboard inserts the result once, in order. Cancel discards the session. No audio is written to storage. English CPU dictation with either S1 mode can split at a 480 ms pause after five seconds. For continuous speech on CPU, Intelligent prefers a quiet point between seven and nine seconds. Other CPU paths prefer a 400 ms pause after 24 seconds or a quiet point between 27 and 30 seconds.

**English Rambler** collects recognized text across audio boundaries. At 480 words or 3,200 characters it cleans a large section while recording so longer notes can continue. Stop flushes any pending text even if the last audio was silence. These are approximate limits checked after each recognition chunk. Very dense input may still exceed the model token limit and fall back to Smart.

**English Intelligent** cleans roughly 15–25 seconds at a time, or up to three chunks. Each cleanup pass can revise up to three sentences from the same paragraph, capped at 512 previous characters. Hex budgets 105 words for the new text and overlap combined, or 70 when recognition has already used 200 ms after Stop. These approximate 45 and 30 seconds at 140 words/min. New speech always takes priority and is never truncated to fit the overlap budget. The rewrite replaces only that buffered suffix and the new batch. Earlier text stays fixed. A rejected rewrite keeps the previous text and uses Smart for the new words when enabled. With final periods turned off, a confirmed sentence break between sections stays in the message. There is no second full-recording pass.

In normal English message fields that allow correction and learning, Intelligent and Rambler use speech from this recording alone for the following checks. No extra switch is needed. The independent settings for learning, contacts and reading the editor still apply.
* Acronyms and mixed-case technical terms become temporary recognition hints. Parakeet on NPU can boost them within a section too. These hints expire with the recording.
* For a similar-sounding word following a technical term, the 38M typing model scores both complete spellings. Parakeet can also flag up to three close calls per recognition chunk from twelve pairs, including **their/there**, **than/then**, **well/will** and **some/sum**. Both choices must compete in the same decoder frame, within 0.35 score units. Ambiguous repeated words and protected spellings are skipped. At microphone start, Hex warms the English model on the typing worker. Each comparison has a 70 ms time limit. A busy typing worker skips the comparison.
* Intelligent targets under 800 ms from Stop to insertion. Earlier queued sections stop waiting for cleanup 240 ms after Stop and the final section at 750 ms. Late cleanup falls back to Smart or formatting rules. Speech recognition is always allowed to finish, so a cold start, a slow decoder or the receiving app can exceed the target. Check **Diagnostics → Last dictation → text inserted** on the phone for actual end-to-end time. The next lines count sections that used S1-mini and fallbacks, timings by model, hint and comparison counts, and how often context crossed a boundary. The report excludes your text.

**Labs → Diagnostics → English cleanup → Intelligent and Rambler** reports 38M warm-up separately and uses fixed English examples and the bundled 11-second speech clip. Install S1-mini and Faster English dictation first. The test uses the selected S1-mini backend and the verified Parakeet NPU path if enabled. The text cases test wording and casing, a pause, a negative control and a simulated close recognition score. The clip exercises the actual decoder and cleanup at the recorder’s pace and checks the sentence break before “Ask”. Its Stop timing is for text readiness. A separate comparison times cleanup alone on the same transcription as one piece, with the normal model timeout. Neither test uses a microphone, editor text, personal vocabulary or contacts. **Copy report** includes the test results alongside the last real dictation’s timing.

**Compare context lengths** measures three warmed S1-mini calls each for 15, 30, 45, 60 and 90 seconds of fixed English text (35 to 210 words). The report gives median and slowest cleanup times and checks details, one surviving copy of a repeated sentence and at least 95% word coverage. The longest passing length must pass all three runs under 450 ms. This estimate reserves 350 ms for the rest of the 800 ms target. Times exclude loading, instruction preparation, speech recognition, Smart and insertion. The test does not change your selected backend or window size.

**Compare long rambles** in the same group isolates S1-mini on your selected backend. Each pair uses identical fixed English text at 140 words/min (280, 420 and 700 words). The streaming side measures 20 sections of 35 words with the live context and validation rules, recording results at 2, 3 and 5 minutes. It estimates the wait after Stop by scheduling those measured calls against the words’ arrival times, including any backlog. Whole transcript cleanup runs once per length, with only instruction preparation overlapping speech. Total work counts preparation on both sides. The test runs back to back and excludes loading, transcription, Smart and insertion. Live dictation still streams.

The report highlights the longest tested whole input that passed, and the longest passing input under one second of cleanup for each approach. The report counts edits to earlier text and distinguishes rejected rewrites from timeouts. The test checks selected names, times and negatives, one surviving copy of each seeded repetition, at least 95% word coverage against the deduplicated reference, and zero fallbacks. These checks cannot establish overall writing quality. Each call has a 12-second limit, so a timeout does not establish the model’s token limit. These specific prompts include instructions and use 387, 536 and 835 tokens. Each leaves room for the full 1,024-token response limit. Real speech varies in pace and token density.

## Optional accelerators

CPU is the default. Stay on CPU if GPU use has caused a display blackout. Under **Settings → Dictation**, choose **Enable** beside one of these options. A successful test selects that mode for dictation. **Use CPU** switches back at any time.

* **Vulkan** keeps the single-token GPU decoder for comparison.
* **Vulkan fast** enables speculative verification on the GPU. Both Vulkan modes keep the Adreno 840 prompt batch limit and synchronize between batches.
* **Hexagon NPU** appears on Snapdragon 8 Elite Gen 5. It needs the phone's public FastRPC driver, access to the compute DSP and v81 support. An unavailable driver or a blocked session leaves CPU selected. No root or firmware changes are required.

Keep Settings open for up to five minutes. Each mode has a separate verification record tied to the firmware. The model must preserve a time and negation, reproduce a question exactly and pass the normal transcript checks on a 70-word section under the dictation deadline. A failed test leaves CPU selected. During a test, dictation uses Smart.

Saved CPU tuning continues to apply. The ARM64 libraries use [llama.cpp v1.3.0](https://github.com/ggml-org/llama.cpp/releases/tag/v1.3.0). CPU inference checks the hardware flags for INT8 matrix multiplication, dot products and FP16 before loading an optimized variant. The worker reuses its thread pool, caps single-token work at four threads and uses up to six for batches on Snapdragon 8 Elite Gen 5. If core frequencies are available it prefers the fastest permitted cores, restoring the caller's affinity when done.

The Vulkan and Hexagon services each run in their own private process. The Hexagon host library links directly to Android's optional vendor driver. Only the v81 DSP program built from pinned sources is staged from the signed APK into private storage. The link-time import library never ships. A missing driver, timeout or dead service during dictation switches to CPU and retries the same section once, with up to 12 additional seconds. Cancellation prevents a retry. Invalid rewrites leave the Smart result intact, or retain the recognized text with Smart turned off.

The private Android code cache holds compiled SPIR-V for static shader recipes and fused operations compiled during verification. Real dictation can reuse matching fused shaders but cannot write new fused variants. The key includes the backend version, firmware, device-specific recipe and optimization setting. Cache misses, evictions and invalid entries trigger recompilation. The driver may still need to build pipelines. No transcript data enters the cache.

## Build

Use Ubuntu with Python 3, JDK 21, Android SDK 36, NDK 27.2.12479018, CMake 3.22.2 or newer, Make, Ninja, patch and stable Rust. The Hexagon build also installs Android NDK 29.0.14206865 with sdkmanager if absent and verifies the SHA-256 of the [Hexagon SDK Community Edition](https://github.com/snapdragon-toolchain/hexagon-sdk/releases/tag/v6.7.0.0) before building. Run these commands from the repository root.

```sh
rustup target add aarch64-linux-android
bash android/devplus/prepare.sh
cd android
bash gradlew -PplusBuild=1 :app:testDebugUnitTest --tests '*DevPlus*Test' :app:assembleDebug
```

The preparation script checks the SHA-256 of the [published ONNX archive](https://github.com/anomalyco/hex/releases/tag/model-cleanup-tagger-3) before extracting its three files. Keep the model directory version in DevPlusCleanup.kt in sync with the first 12 checksum characters when upgrading. Generated assets, native libraries and Cargo outputs should stay local.

Rust normally sets thread names on Android via prctl. The Android library declines these optional calls with ENOSYS. Hex's existing native import and export checks run on the library and again on the packaged libraries.

For a Linux JVM smoke test after extracting the model, run from android/devplus with JDK 21.

```sh
cargo build --release --locked
java smoke/DevPlusCleanup.java "$PWD/target/release/libhexcleanup.so" "$PWD/../app/src/debug/assets/cleanup-v3"
```

To run the optional real-weight typing test on Linux x86-64 after preparation, run from the repository root with JDK 21 and GCC 13 or newer. The test checks incremental inference against a fresh context, edits, the full window, and tap and swipe decisions.

```sh
cd android
g++ -O3 -march=native -std=c++17 -pthread -shared -fPIC -fvisibility=hidden \
    -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" app/src/main/cpp/typing/typing.cpp \
    -o "$PWD/devplus/target/libhextyping.so"
JAVA_TOOL_OPTIONS="-Dhex.typing.library=$PWD/devplus/target/libhextyping.so" \
    bash gradlew --no-daemon :app:testDebugUnitTest --tests '*DevPlusContextTest' --rerun-tasks
```

## Measure cleanup on the Find X9 Ultra

During recording, only the fixed S1-mini instructions and control line go into the prepared context. Each dictation consumes that context once. For CPU, Vulkan fast and Hexagon, Hex uses the input as a draft to check up to 16 likely copied tokens in one pass. After a mismatch it discards unused predictions and shrinks the batch. All backends use greedy decoding and the same transcript checks. Floating-point differences can change the result.

On Snapdragon 8 Elite Gen 5 (SM8850), Smart requests half precision for 40 large projections when native FP16 is supported. It retains full precision for attention scores, normalization, the classifier heads and decoding. If the graph layout or warm-up fails it retries the original full-precision model.

Use a debuggable Dev Plus APK with USB debugging and ADB. First run the app and choose a single cleanup mode. Enable the baseline with the following commands while idle. Force-stopping the app also stops its keyboard. Reopen it before testing.

```sh
adb shell run-as ly.anoma.hex.devplus touch no_backup/cleanup-baseline
adb shell am force-stop ly.anoma.hex.devplus
```

Warm up with one dictation. Then capture only timing events with `adb logcat -v raw -T "$(adb shell date +%s).000" -s HexDevPlus:D > baseline.log`. Repeat the same set of at least 20 short and long dictations and stop capture with Ctrl-C. Keep the same speech model, mode, thermal conditions and Vulkan setting. Check the output for changes to meaning, numbers and negations.

Remove the switch and repeat the same warm-up and capture into `optimized.log` with the optimized defaults.

```sh
adb shell run-as ly.anoma.hex.devplus rm no_backup/cleanup-baseline
adb shell am force-stop ly.anoma.hex.devplus
# Reopen Hex and warm up before capturing
adb logcat -v raw -T "$(adb shell date +%s).000" -s HexDevPlus:D > optimized.log
python3 android/devplus/smoke/compare.py Intelligent baseline.log optimized.log
```

Check `Smart fp16=true` during optimized startup and `adreno840=true` during Vulkan recording. Substitute Smart or Rambler for Intelligent as appropriate. The script adds Smart and S1-mini waits for each accepted rewrite, excluding speech recognition and final keyboard rendering. Compare acceptance rates alongside latency. A fallback is never a successful speedup. Benchmark cold starts separately.

For Linux smoke tests run the following from android/devplus after the release build above. Both precision paths use the same bundled model. Host timings do not predict Android performance.

```sh
for half in false true; do
    for bench in false true; do
        java -Dhalf="$half" -Dbenchmark="$bench" smoke/DevPlusCleanup.java "$PWD/target/release/libhexcleanup.so" "$PWD/../app/src/debug/assets/cleanup-v3"
    done
done
g++ -std=c++17 -O2 smoke/copy_decode.cpp -o /tmp/copy-test && /tmp/copy-test
```

## Compare performance on this phone

Use **Labs → Diagnostics → Dev Plus performance → Run full performance report**, then **Copy performance report**. Use the keyboard, clipboard panel and GIF search first if you want activity counts. The report compares English predictions, tap corrections, swipe ranking, contact names, imported words, emoji, clipboard previews, 38M repairs and S1-mini instruction reuse on fixed examples. It includes the last dictation timings when available. Copied text, actual contact names and microphone audio are excluded. UI counts reset on process restart. Worker CPU time measures processor use. Measuring battery drain requires a separate power trace.

## Reuse unchanged cleanup libraries in CI

On GitHub Actions, `prepare.sh` downloads a specific previously signed APK in parallel with model preparation. The helper in `app/src/main/cpp/reuse_native.py` checks the NDK revision, a digest of the S1 source tree and build inputs, and the pinned SHA-256 of the entire APK. It copies only six ARM64 S1 libraries, the Hexagon payload and their licenses. It can also restore the Rust cleanup library when the exact Rust compiler, Cargo manifests and lockfile, build flags, native shim, Android crate and upstream cleanup sources match. A Rust mismatch runs Cargo normally. JNI export and native import checks run on both paths. The model packs, typing library, Android code, tests and APK signing run on each changed build.

Local builds, cache misses and `HEX_S1_REBUILD=1` use the source build. After changing native inputs, first publish a source build. To refresh the pins, verify the new APK against the release feed and the existing signing certificate, then update the APK URL, SHA-256 and input digests together. Check the Rust compiler version in the build log. Compute the input digests from a clean checkout of the source build with `cd android/app/src/main/cpp && python3 -B -c 'import reuse_native as s; print(s.fingerprint(s.CPP), s.rust_fingerprint(s.CPP.parents[4]))'`.
