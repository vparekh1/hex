//! Dev Plus JNI adapter. The single Kotlin worker owns the model for its lifetime.
mod projections;
use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::{jboolean, jstring},
};
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

#[allow(dead_code)]
mod dictation {
    mod english_casing {
        include!(concat!(env!("OUT_DIR"), "/casing.rs"));
    }
    pub mod cleanup {
        include!(concat!(env!("OUT_DIR"), "/guard.rs"));
        mod stage {
            #[derive(Debug)]
            pub enum Skip {
                Failed(String),
            }
        }
        pub mod v2 {
            include!(concat!(env!("OUT_DIR"), "/modules.rs"));
            mod runtime {
                pub(super) const WARM_UP: &str = "Um, so I was going to send the notes at two thirty, actually let's meet tomorrow.";
            }
            use super::{guard::ProtectedTerms, stage::Skip};
            use std::{
                cell::RefCell,
                path::Path,
                time::{Duration, Instant},
            };
            use v3::{config::Asr, runtime::Runtime};

            thread_local! {
                static MODEL: RefCell<Option<Runtime>> = const { RefCell::new(None) };
            }

            pub fn load(folder: &str) -> Result<(), String> {
                MODEL.with_borrow_mut(|slot| {
                    if slot.is_none() {
                        *slot =
                            Some(Runtime::load(Path::new(folder)).map_err(|Skip::Failed(s)| s)?);
                    }
                    Ok(())
                })
            }

            pub fn release() {
                MODEL.with_borrow_mut(|slot| *slot = None);
            }

            pub fn clean(
                input: &str,
                hints: &str,
                faster: bool,
                casual: bool,
            ) -> Result<String, String> {
                let deadline = Instant::now() + Duration::from_millis(2000);
                let asr = if faster { Asr::Parakeet } else { Asr::Qwen3 };
                let protected = ProtectedTerms::new(hints.lines());
                MODEL.with_borrow(|slot| {
                    let model = slot.as_ref().ok_or("cleanup model unavailable")?;
                    input
                        .split('\n')
                        .map(|line| {
                            if line.trim().is_empty() {
                                return Ok(line.to_owned());
                            }
                            let atoms = atoms::Atoms::new(line);
                            let scores =
                                model.score(&atoms.model_words(), asr, casual, Some(deadline))?;
                            let (out, _, _) =
                                v3::decode(&atoms, &scores, &model.config, asr, &protected)?;
                            if out.trim().is_empty() || Instant::now() >= deadline {
                                return Err("empty or late cleanup".into());
                            }
                            Ok(out)
                        })
                        .collect::<Result<Vec<_>, String>>()
                        .map(|lines| lines.join("\n"))
                })
            }
        }
    }
}
pub use dictation::cleanup::v2::{clean, load, release};

// Never unwind across JNI or log text. A failed request returns null for
// Android's existing rules to handle the complete original utterance.
#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_DevPlusCleanup_loadModel(
    mut env: JNIEnv,
    _: JObject,
    path: JString,
    half: jboolean,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let path: String = env.get_string(&path).ok()?.into();
        // Host smoke tests can also request the portable half implementation.
        if half != 0 && cfg!(target_os = "android") && !tract_linalg::has_fp16() {
            return None;
        }
        projections::HALF.set(half != 0);
        load(&path).ok()
    }))
    .ok()
    .flatten()
    .is_some() as jboolean
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_DevPlusCleanup_runModel(
    mut env: JNIEnv,
    _: JObject,
    text: JString,
    terms: JString,
    faster: jboolean,
    casual: jboolean,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let text: String = env.get_string(&text).ok()?.into();
        let terms: String = env.get_string(&terms).ok()?.into();
        let result = clean(&text, &terms, faster != 0, casual != 0).ok()?;
        Some(env.new_string(result).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_DevPlusCleanup_unloadModel(_: JNIEnv, _: JObject) {
    let _ = catch_unwind(release);
}
