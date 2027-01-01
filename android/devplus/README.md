# Hex Dev Plus for Android

This fork builds an independent ARM64 debug APK on pushes to the dev-plus branch. The application ID is `ly.anoma.hex.devplus`. It can coexist with Hex Dev, Hex Preview and the Play build. Push and nightly builds use the same persistent signing certificate. Export any settings or vocabulary you want to keep before replacing the old temporary-key Dev Plus build. Subsequent builds signed with this certificate install in place.

## Set up the signing identity once

On your Linux computer, use GitHub CLI, keytool, OpenSSL and GNU coreutils. Run `bash scripts/setup-hex-dev-plus.sh` from the dev branch. The script authenticates to GitHub, creates a dedicated PKCS12 signing key in `~/.config/hex-dev-plus/`, saves its signing bundle in the repository's HEX_DEV_PLUS_SIGNING Actions secret, and requests the first build. Keep an encrypted backup of the entire local directory. The private key and its password must stay out of the repository. Only trusted maintainers should be able to change workflows.

The signing runner checks the Android package and certificate. The first successful signed build pins the certificate SHA-256 in hex-builds/hex-dev-plus-latest.json. A missing secret, a different certificate or a stale version code prevents publishing a replacement. Re-run the script with the original local backup if the secret needs restoring. Install the final Hex-Dev-Plus.apk artifact. The intermediate candidate.bin and local Gradle builds use temporary keys.

## Update Dev Plus

Install the first signed APK from the [Dev Plus prereleases](https://github.com/vparekh1/hex/releases). Both pushes and changed nightly builds publish a new APK. The workflow checks the release asset against the isolated signing job's artifact before updating the feed.

Turn on **Settings → Labs → Dev Plus updates** to check GitHub about every six hours and automatically download on unmetered networks. Android schedules background work and may defer it to save power. Opening Hex also checks when due. **Check for updates** works with the switch off. **Download** uses your current connection, including mobile data. On Home or in Labs, tap **Install**. If Android asks, allow installs from Hex Dev Plus, go back and tap **Install** again. Confirm the system installer. The Play and Preview builds do not use this updater.

Hex verifies SHA-256, the exact app package and version, a higher version code and the installed signing certificate before staging an APK and again before opening the installer. Downloads stay in private, evictable storage. No GitHub account or token is required for public prereleases.

## Try smart context autocorrect

Turn on **Settings → Labs → Keyboard → Smart context autocorrect** and leave autocorrect on. This experiment is off by default. It applies to taps and swipes in ordinary text and message fields. It does not change dictation cleanup. Passwords, email addresses, URLs, fields that disallow suggestions or learning and layouts without a typing model are excluded.

With smart context enabled, the English keyboard offers up to three alternatives for the **current word** after a swipe or a 100 ms pause in typing. The 38M model scores plausible matches using the text before that word. The strongest suggestion is in the center. A pending automatic correction keeps its place, and personal words, contact spellings and shortcuts stay protected. A full row of three takes precedence over the emoji slot. Tapping an alternative replaces the current word. Pressing Space keeps the usual correction rules and the next-word suggestions still use the word-pair dictionary.

Choose **English swipe context** under Smart context autocorrect. Light, Balanced (default) and Strong give progressively more weight to recent words when the finger path is ambiguous. All three allow a highly likely word to overtake a rare reading that has no whole-word score. Personal words, tap correction and non-English layouts keep their existing behavior.

**Swipe contact names** is optional and off by default under Smart context autocorrect. With Android Contacts permission, the English keyboard reads only structured given and family names on a background thread and holds an index in memory. It adds swipe candidates after person cues such as “call”, “I met” and “thanks,”. Swipe a given name and then its matching surname separately. Supported names use English letter paths, preserving accents and punctuation in the result. No contacts are copied into the personal dictionary or used to train a model. Turn the switch off to clear the index. You can also revoke Contacts in Android settings.

The Dev Plus build bundles about 72 MiB from the [iPhone HexTypingLM 38M release](https://github.com/anomalyco/hex/releases/tag/ios-typing-lm-v1). Preparation verifies the archive SHA-256 before packing the FP16 tensors and byte-level tokenizer. The model runs locally. No input is written to disk or sent to a server by the neural scorer. It looks at up to 96 characters from this line, keeping the last 31 tokens plus the start token. The worker drops context when you change fields or hide the keyboard.

On the **English layout** on Snapdragon 8 Elite Gen 5 (SM8850), Hex defaults to one worker for one to three new tokens and up to four threads with ARM widening FP16 multiply-add instructions for four or more. It counts the tokens left after reusing the common prefix. On a Find X9 Ultra, the single-token median was 3.6 ms standard versus 4.2 ms parallel. Switching sentences took 14.0 ms standard versus 10.7 ms parallel. Four tokens fill one native tile. The two- and three-token cases are estimates. The worker reuses helper threads between predictions. The original FP16 weights stay unchanged. The projections round their inputs to FP16 and accumulate in FP32. Attention, normalization and softmax stay in full precision. The final layer computes only the last output while still caching keys and values for every position. The GPU stays available for S1-mini. Other processors and layouts use the original decoder. If the instructions are unavailable or a calculation fails, Hex retries with the standard model and a fresh cache.

To measure on the Find X9 Ultra, enable **Smart context autocorrect** and tap **English typing speed → Test** in the same Labs panel. The test uses fixed English prompts and separate caches. It checks four word scores against the reference, then alternates which path runs first and reports the median of 15 measurements for each path. One test changes only the final token and one switches between sentences. Times include tokenization and scoring after warmup. They exclude loading the model, rendering and touch processing. The test saves a choice for each case on this firmware. It chooses parallel only when it cuts the median by more than 5%. The next field uses the new profile. No test results leave the device.

If a prediction is late, absent or for different text, Hex uses its ordinary decoder. The model reranks plausible words from taps and swipes. It doesn't generate arbitrary rewrites or revise the preceding word with right-hand context.

To compare on your phone, use the same layout and autocorrect settings in both runs. Alternate the switch off and on. Try tapping “The dog wagged its rail” with the R near T, then with R centered. Check ordinary names, custom words, gesture previews and backspace undo. Test both a newly opened keyboard and one that has been in use for several sentences. Device speed and correction rates require a phone benchmark.

## Remove a personal word

Type or swipe the saved word and hold it in the suggestion strip. Tap the removal message to confirm, or use the × to cancel. A saved word keeps the left slot so you can reach it even when all three suggestions would otherwise be alternatives. Removing the word deletes the matching Android personal dictionary entry for the displayed locale, affecting other keyboards that use that dictionary. It leaves the current text alone. Built-in words, imported-only words, contacts and shortcuts cannot be deleted this way. A separate remembered rejection can still prevent a correction.

## Review rejected autocorrections

Open **Settings → Keyboard → Rejected corrections**. The list groups explicit autocorrection undos by language and spelling pair. One undo keeps the current spelling. Two stop that correction in future. **Restore** removes the count for that pair. **Restore all corrections** asks for confirmation. Neither changes the Android personal dictionary or touch learning.

Enable **Save rejected spellings** on the review page to see both words for future undos. This is off by default. Hex stores only the count and a fingerprint by default. When enabled, the words, language and time of the latest rejection are encrypted on this device with an Android Keystore key. Turning it off removes the encrypted labels. Passwords and fields that forbid learning are excluded. Entries without a readable label still appear with their count. For an earlier English rejection, enter both spellings in the lookup fields to find and restore just that pair.

## Choose a cleanup mode

In Hex Dev Plus, open Settings → Dictation, enable **Clean up what I say** and tap **Keyboard cleanup**. You can also choose **Cleanup mode** from the keyboard menu. The keyboard shortcut turns on cleanup. Select English and a style other than Verbatim. Only English keyboard dictation uses the added models. Verbatim, translation, other languages and non-keyboard recording retain their existing behavior.

* **Standard** uses the normal Android rules.
* **Smart** is the default for existing installs. The bundled CleanupTagger v3.1 runs offline on a worker after replacements and vocabulary. If it fails or takes over 2.2 seconds, the Android rules take over.
* **Intelligent** sends Smart output to S1-mini by Superwhisper for English dictation cleanup. It uses the model’s semi-formal prose profile and the [iPhone transcript checks](https://github.com/anomalyco/hex/blob/dc0f6c070a47845aab6227d022f90033c709c3d2/ios/HEXMobile/TranscriptCleanup.swift), with additional checks for control tokens and a missing final question mark.
* **Rambler** uses the same English model and profile with more room to shorten the wording. It can trim adjacent identical sentences of at least four words after punctuation. It leaves similar phrases alone. Both modes check digits, negatives, pronouns, overlap and signs of an answer. Review edits before sending. The model may preserve repetition and does not reliably summarize long passages.

For the last two modes, tap **Download** in Dictation once. This fetches the [623 MB Q6_K conversion](https://github.com/tjmehta/s1-mini-gguf-q6k/releases/tag/v1) of [S1-mini by Superwhisper](https://huggingface.co/superwhisper/s1-mini) (Apache 2.0 with a naming term). The app verifies the file size and SHA-256 and stores the model privately outside backups. Keep Settings open during download. A partial download can be resumed or deleted. Inference stays on device. Opening the updated app removes the retired 1.7B weights and partial file. The saved cleanup mode stays selected and uses Smart until the new download finishes. CPU is the default even on devices that had verified Vulkan with the old model.

The keyboard preloads weights while recording. S1-mini has 2,048 context tokens, up to 1,024 generated tokens and a 12-second rewrite budget per backend per section on Android. Missing weights, low memory, overly long input, timeout or a rejected rewrite leave the Smart result intact. The keyboard then applies your style and vocabulary. The S1-mini worker releases the model after a minute of inactivity. The settings row shows the last S1-mini result status without any transcript.

## Long dictation and CPU test

Dev Plus records up to 30 minutes. During English keyboard dictation with Intelligent or Rambler, Hex can send completed sections for transcription and cleanup at a 600 ms pause after eight seconds. All modes still prefer a 400 ms pause after 24 seconds or a quiet point between 27 and 30 seconds of continuous speech. Continuous speech can split a word. Text is inserted together after Stop, in order, once the tail and queued work finish. Cancel discards the entire session. No audio is written to storage. Each section has independent cleanup context, so review the joins before sending.

**Settings → Dictation → S1-mini CPU benchmark → Test** runs ten fixed 70-word English sections through the installed CPU model and tests Intelligent on two short prompts. It simulates 140 words per minute in continuous 30-second sections, without early pauses and without waiting in real time. The 2-, 3- and 5-minute estimates subtract the processing time that fits while you speak. They include remaining S1-mini work and exclude speech recognition, Smart cleanup and UI time. The report counts accepted results, key detail checks, word counts and fallbacks. These checks do not measure overall editing quality. Testing leaves the chosen backend unchanged.

After **Test Vulkan** passes, choose **Settings → Dictation → S1-mini CPU vs Vulkan → Compare**. Hex runs the same ten Rambler sections on CPU, unloads the model, then repeats them through the Vulkan service. Both runs use the normal 12-second rewrite limit. The comparison shows estimated waits after Stop at 2, 3 and 5 minutes, plus model load time and total processing time for each run. If any section falls back, Hex skips the speed comparison for every duration containing it. A GPU service failure ends the comparison and shows the CPU results and error. Dictation uses Smart during the test. You can cancel without changing your selected backend. For more consistent results, start with a cool phone and repeat the test.

## Optional Vulkan comparison

Stay on CPU if GPU use has caused a display blackout. After the model download, open **Settings → Dictation → S1-mini on CPU → Test Vulkan**. Keep Settings open for up to five minutes while the phone compiles shaders and checks three fixed sample transcripts. The test shows elapsed time, the current step, and how many shaders were compiled, reused and saved. Failures include the last step. The normal runtime budget is unchanged. The first two probes must preserve a negation and time and a question exactly. Then a 70-word Rambler section must finish and pass validation using the normal service and 12-second request deadlines. You can tap **Use CPU** at any time. Standard and Smart are unchanged.

The ARM64 inference libraries use [llama.cpp v1.3.0](https://github.com/ggml-org/llama.cpp/releases/tag/v1.3.0). This includes the [Qualcomm 8-bit vector workaround](https://github.com/ggml-org/llama.cpp/pull/30821) for the Adreno 840 and related devices. The app uses Android's installed Vulkan driver and makes no system changes. GPU inference runs in a private service process with flash attention disabled. The CPU library has no Vulkan dependency.

The CPU path checks Android’s ARM64 hardware capabilities before loading the dot product and FP16 variant. This allows Snapdragon 8 Elite Gen 5 devices to use accelerated quantized kernels and keeps a baseline ARM64 library available for other phones. The Vulkan worker has its own library and verification profile. If the driver reports VK_ERROR_UNKNOWN when creating a pipeline, Hex retries that pipeline once with driver optimization disabled. A second failure reports the kernel name and error code.

The private Android code cache holds compiled SPIR-V for static shader recipes and fused operations compiled during verification. Real dictation can reuse matching fused shaders but cannot write new fused variants. The key includes the backend version, firmware, device-specific recipe and optimization setting. Cache misses, evictions and invalid entries trigger recompilation. The driver may still need to build pipelines. No transcript data enters the cache.

A failed check keeps CPU selected. A runtime GPU disconnect, timeout or empty result switches to CPU and retries the same section once, with up to 12 additional seconds. Cancellation prevents a retry. The benchmark never retries a GPU sample on CPU. The normal transcript guard still checks every rewrite. A failed validation retains the Smart result. The three test cases cannot guarantee correctness on every prompt. After a firmware fingerprint change or a model/backend revision, rerun the test. If updating llama.cpp, also bump the verified profile in S1Worker.kt.

## Build

On Ubuntu with Python 3, JDK 21, Android SDK 36, NDK 27.2.12479018, CMake 3.22.1 Ninja, patch and stable Rust, run these commands from the repository root.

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

During recording, only the fixed S1-mini instructions and control line go into the prepared context. Each dictation consumes that context once. For CPU inference, Hex uses the input as a draft to check up to 16 likely copied tokens in one pass. After a mismatch it discards unused predictions and shrinks the batch. Vulkan uses single-token generation and limits Adreno 840 prompt batches to 64 tokens. Both backends use greedy decoding and the same transcript checks. Floating-point differences can change the result.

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

Check `Smart fp16=true` during optimized startup, `S1-mini CPU dotprod=true` on capable ARM64 CPUs and `adreno840=true` during Vulkan recording. Substitute Smart or Rambler for Intelligent as appropriate. The script adds Smart and S1-mini waits for each accepted rewrite, excluding speech recognition and final keyboard rendering. Compare acceptance rates alongside latency. A fallback is never a successful speedup. Benchmark cold starts separately.

For Linux smoke tests run the following from android/devplus after the release build above. Both precision paths use the same bundled model. Host timings do not predict Android performance.

```sh
for half in false true; do
    for bench in false true; do
        java -Dhalf="$half" -Dbenchmark="$bench" smoke/DevPlusCleanup.java "$PWD/target/release/libhexcleanup.so" "$PWD/../app/src/debug/assets/cleanup-v3"
    done
done
g++ -std=c++17 -O2 smoke/copy_decode.cpp -o /tmp/copy-test && /tmp/copy-test
```
