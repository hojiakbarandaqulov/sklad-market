#!/usr/bin/env bash

# Mavjud akkauntga Google hisobini bog'lashdan oldin uning parolini tekshiradi.
# Serverda loyiha papkasidan ishga tushiring: bash scripts/configure-google-password-link.sh
set -euo pipefail

CONTAINER="${KEYCLOAK_CONTAINER:-keycloak}"
REALM="${KEYCLOAK_REALM:-market-realm}"
PROVIDER="${KEYCLOAK_GOOGLE_ALIAS:-google-login}"
FLOW="sklad-google-password-link"
KC_CONFIG="/tmp/sklad-google-password-link-$$.config"
WORK_DIR="$(mktemp -d)"

cleanup() {
    docker exec "$CONTAINER" rm -f "$KC_CONFIG" >/dev/null 2>&1 || true
    rm -f "$WORK_DIR/flows.json" "$WORK_DIR/executions.json" "$WORK_DIR/requirements.tsv"
    rmdir "$WORK_DIR"
}
trap cleanup EXIT

command -v python3 >/dev/null
docker inspect --format '{{.State.Running}}' "$CONTAINER" | grep -qx true

# Admin paroli konteyner muhitidan olinadi. Token faqat vaqtinchalik faylda turadi.
docker exec "$CONTAINER" bash -c '
    umask 077
    exec /opt/keycloak/bin/kcadm.sh config credentials --config "$1" \
        --server http://127.0.0.1:8080 --realm master \
        --user "${KEYCLOAK_ADMIN:?KEYCLOAK_ADMIN kerak}" \
        --password "${KEYCLOAK_ADMIN_PASSWORD:?KEYCLOAK_ADMIN_PASSWORD kerak}"
' _ "$KC_CONFIG"

kc() {
    docker exec "$CONTAINER" /opt/keycloak/bin/kcadm.sh "$@" --config "$KC_CONFIG" -r "$REALM"
}

# Bitta Google provayderiga maxsus oqim biriktiriladi.
PREVIOUS_FLOW="$(kc get "identity-provider/instances/$PROVIDER" --fields firstBrokerLoginFlowAlias |
    python3 -c 'import json,sys; print(json.load(sys.stdin).get("firstBrokerLoginFlowAlias") or "first broker login")')"
kc get authentication/flows > "$WORK_DIR/flows.json"
if ! python3 -c 'import json,sys; sys.exit(0 if any(f["alias"] == sys.argv[1] for f in json.load(sys.stdin)) else 1)' "$FLOW" < "$WORK_DIR/flows.json"; then
    kc create authentication/flows/first%20broker%20login/copy -s "newName=$FLOW"
fi

kc get "authentication/flows/$FLOW/executions" > "$WORK_DIR/executions.json"
python3 - "$WORK_DIR/executions.json" > "$WORK_DIR/requirements.tsv" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    executions = json.load(source)
requirements = {
    "idp-confirm-link": "DISABLED",
    "idp-email-verification": "DISABLED",
    "idp-username-password-form": "REQUIRED",
}
for provider, requirement in requirements.items():
    matches = [entry for entry in executions if entry.get("providerId") == provider]
    if len(matches) != 1:
        raise SystemExit("Kutilgan Keycloak qadami topilmadi: " + provider)
    print(matches[0]["id"], requirement, sep="\t")
PY

# Tasdiqlash oynasi o'tkaziladi. Mavjud akkaunt egasi parol bilan tasdiqlanadi.
# Nusxadagi boshqa qadamlar, jumladan mavjud OTP tekshiruvi, saqlanadi.
while IFS=$'\t' read -r EXECUTION REQUIREMENT; do
    kc update "authentication/flows/$FLOW/executions" -n -s "id=$EXECUTION" -s "requirement=$REQUIREMENT"
done < "$WORK_DIR/requirements.tsv"

kc get "authentication/flows/$FLOW/executions" > "$WORK_DIR/executions.json"
python3 - "$WORK_DIR/executions.json" "$WORK_DIR/requirements.tsv" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    actual = {entry["id"]: entry["requirement"] for entry in json.load(source)}
with open(sys.argv[2], encoding="utf-8") as source:
    for line in source:
        execution, requirement = line.strip().split("\t")
        if actual.get(execution) != requirement:
            raise SystemExit("Keycloak oqimi tekshiruvdan o'tmadi")
PY

# Faqat tekshirilgan oqim ishga ulanadi. Yangi Google akkaunt yaratish qadami qoladi.
kc update "identity-provider/instances/$PROVIDER" -s "firstBrokerLoginFlowAlias=$FLOW"
CURRENT_FLOW="$(kc get "identity-provider/instances/$PROVIDER" --fields firstBrokerLoginFlowAlias |
    python3 -c 'import json,sys; print(json.load(sys.stdin).get("firstBrokerLoginFlowAlias", ""))')"
test "$CURRENT_FLOW" = "$FLOW"
printf 'Google akkauntni parol bilan boglash oqimi ulandi. Realm=%s, provider=%s\n' "$REALM" "$PROVIDER"
printf 'Oldingi oqim: %s\n' "$PREVIOUS_FLOW"
