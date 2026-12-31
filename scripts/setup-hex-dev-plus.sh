#!/usr/bin/env bash
# Run on the owner's Linux computer. Only a public certificate hash goes in the build log.
set -euo pipefail
set +x
umask 077
repo=vparekh1/hex
export GH_HOST=github.com
for exe in gh keytool openssl sha256sum base64; do
  command -v "$exe" >/dev/null || { echo "Install $exe first. On Ubuntu, install gh, default-jre-headless and openssl." >&2; exit 1; }
done
if ! gh auth status -h github.com >/dev/null 2>&1; then
  gh auth login -h github.com -p https -w
fi
[[ "$(gh api user --jq .login)" == vparekh1 ]] || { echo 'Select the vparekh1 account in gh first.' >&2; exit 1; }
dir="$HOME/.config/hex-dev-plus"
mkdir -p "$dir"
chmod 700 "$dir"
key="$dir/plus.p12"
pass="$dir/password"
names=$(gh secret list --repo "$repo" --json name --jq '.[].name')
pin=$(gh api "repos/$repo/contents/hex-dev-plus-latest.json?ref=hex-builds" --jq '.content | @base64d | fromjson | .signer_sha256 // ""')
if [[ ! -f "$key" ]]; then
  if [[ -e "$pass" || -n "$pin" ]] || grep -qx HEX_DEV_PLUS_SIGNING <<<"$names"; then
    echo "Existing signing identity detected. Restore $dir from your backup before continuing." >&2
    exit 1
  fi
  openssl rand -hex 32 > "$pass"
  keytool -genkeypair -alias devplus -keystore "$key" -storetype PKCS12 \
    -storepass:file "$pass" -keypass:file "$pass" -keyalg RSA -keysize 3072 \
    -validity 14610 -dname 'CN=Hex Dev Plus, O=vparekh1' -noprompt
fi
chmod 600 "$key" "$pass"
cert=$(keytool -exportcert -alias devplus -keystore "$key" -storepass:file "$pass" | sha256sum | cut -d' ' -f1)
if [[ -n "$pin" && "$pin" != "$cert" ]]; then
  echo "The published signer differs from this backup. Refusing to replace the key." >&2
  exit 1
fi
if grep -qx HEX_DEV_PLUS_SIGNING <<<"$names" && [[ -z "$pin" ]]; then
  echo "Signing secret already present. Leaving it unchanged."
else
  # First 65 bytes are the generated password and its newline. The rest is the PKCS12 file.
  [[ $(wc -c < "$pass") -eq 65 ]]
  cat "$pass" "$key" | base64 -w0 | gh secret set HEX_DEV_PLUS_SIGNING --repo "$repo"
fi
printf 'Keep a private backup of %s. Never share either file.\nCertificate SHA-256 %s\n' "$dir" "$cert"
gh workflow run hex-dev-plus-nightly.yml --repo "$repo" --ref dev
echo 'Dev Plus check requested. Follow it at https://github.com/vparekh1/hex/actions/workflows/hex-dev-plus-nightly.yml'
