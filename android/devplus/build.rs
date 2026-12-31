// Compile the repository's schema-3 implementation directly. The rest of
// the desktop app (Tauri, platform speech backends, settings) stays out.
use std::{env, fs, path::PathBuf};

fn main() {
    let src = PathBuf::from("../../src/dictation").canonicalize().unwrap();
    let output = PathBuf::from(env::var_os("OUT_DIR").unwrap());
    let cleanup = src.join("cleanup");
    fs::write(
        output.join("guard.rs"),
        format!("#[path = {:?}] mod guard;", cleanup.join("guard.rs")),
    )
    .unwrap();
    println!("cargo:rerun-if-changed={}", cleanup.display());
    println!(
        "cargo:rerun-if-changed={}",
        src.join("english_casing.rs").display()
    );
    let mut modules = String::new();
    for name in [
        "atoms", "bpe", "clock", "crf", "decode", "itn", "safety", "v3",
    ] {
        let path = cleanup.join(format!("v2/{name}.rs"));
        // A #[path] file with nested modules needs its own module directory.
        let path = if matches!(name, "itn" | "v3") {
            let folder = output.join(name);
            fs::create_dir_all(&folder).unwrap();
            for file in fs::read_dir(cleanup.join("v2").join(name)).unwrap() {
                let file = file.unwrap();
                if file.path().is_file() {
                    fs::copy(file.path(), folder.join(file.file_name())).unwrap();
                }
            }
            fs::copy(path, folder.join("mod.rs")).unwrap();
            folder.join("mod.rs")
        } else {
            path
        };
        modules.push_str(&format!("#[path = {path:?}] mod {name};\n"));
    }
    let model = cleanup.join("v2/onnx/model.rs");
    modules.push_str(&format!("#[path = {model:?}] mod onnx;\n"));
    fs::write(output.join("modules.rs"), modules).unwrap();

    // Only this pure helper in english_casing is needed by v3/render.
    let casing = fs::read_to_string(src.join("english_casing.rs")).unwrap();
    let mut helpers = String::new();
    for (start, end) in [
        (
            "const LEAD_OPENERS_BEFORE_ABBREV:",
            "const PRONOUN_I_OPENERS:",
        ),
        (
            "const CLI_ONLY_COMMANDS:",
            "const NON_PRONOUN_I_PREDECESSORS:",
        ),
        ("pub(crate) fn preserves_lowercase_sentence_start(", "\n}"),
    ] {
        let start = casing.find(start).expect("upstream casing helper changed");
        let section = &casing[start..];
        let end_at = section.find(end).expect("upstream casing boundary changed");
        if end == "\n}" {
            helpers.push_str(&section[..end_at + 2]);
        } else {
            helpers.push_str(
                &section[..end_at]
                    .lines()
                    .filter(|l| !l.starts_with("///"))
                    .collect::<Vec<_>>()
                    .join("\n"),
            );
        }
        helpers.push('\n');
    }
    fs::write(output.join("casing.rs"), helpers).unwrap();
}
