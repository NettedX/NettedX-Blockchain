#!/bin/sh

# NettedX window operator. It intentionally uses only POSIX shell and Foundry's
# cast binary, both of which are already present in the blockchain image.

set -u

RPC_URL=${RPC_URL:-http://anvil:8545}
NETTING_ADDRESS=${NETTING_ADDRESS:-}
NETTING_ADDRESS_FILE=${NETTING_ADDRESS_FILE:-/app/address-data/addresses.json}
PRIVATE_KEY=${PRIVATE_KEY:-}
POLL_SECONDS=${POLL_SECONDS:-1}
RETRY_SECONDS=${RETRY_SECONDS:-3}
MAX_CATCH_UP_ACTIONS=${MAX_CATCH_UP_ACTIONS:-20}

timestamp() {
    date -u '+%Y-%m-%dT%H:%M:%SZ'
}

log() {
    printf '%s %s\n' "$(timestamp)" "$*"
}

fatal() {
    log "ERROR: $*" >&2
    exit 2
}

is_positive_integer() {
    case "$1" in
        ''|*[!0-9]*|0) return 1 ;;
        *) return 0 ;;
    esac
}

read_netting_address() {
    if [ -n "$NETTING_ADDRESS" ]; then
        return 0
    fi

    [ -r "$NETTING_ADDRESS_FILE" ] || return 1

    NETTING_ADDRESS=$(sed -n \
        's/.*"NETTEDX_NETTING_CONTRACT_ADDRESS"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' \
        "$NETTING_ADDRESS_FILE" | sed -n '1p')

    [ -n "$NETTING_ADDRESS" ]
}

send_action() {
    action=$1
    output=$(cast send "$NETTING_ADDRESS" "$action()" \
        --private-key "$PRIVATE_KEY" \
        --rpc-url "$RPC_URL" \
        --json 2>&1)
    status=$?

    if [ "$status" -ne 0 ]; then
        log "WARN: $action failed: $output" >&2
        return 1
    fi

    log "$action confirmed"
}

process_due_actions() {
    action_count=0

    while [ "$action_count" -lt "$MAX_CATCH_UP_ACTIONS" ]; do
        state=$(cast call "$NETTING_ADDRESS" \
            'automationState()(bool,bool)' \
            --rpc-url "$RPC_URL" 2>&1)
        status=$?

        if [ "$status" -ne 0 ]; then
            log "WARN: automationState call failed: $state" >&2
            return 1
        fi

        # cast prints tuple values separated by whitespace/newlines.
        set -- $state
        freeze_needed=${1:-}
        settlement_needed=${2:-}

        case "$freeze_needed:$settlement_needed" in
            true:true|true:false|false:true|false:false) ;;
            *)
                log "WARN: could not decode automationState response: $state" >&2
                return 1
                ;;
        esac

        if [ "$freeze_needed" = true ]; then
            send_action freezeWindow || return 1
            action_count=$((action_count + 1))
            continue
        fi

        if [ "$settlement_needed" = true ]; then
            send_action executeWindow || return 1
            action_count=$((action_count + 1))
            continue
        fi

        return 0
    done

    log "WARN: reached MAX_CATCH_UP_ACTIONS=$MAX_CATCH_UP_ACTIONS; catch-up will continue next poll" >&2
}

command -v cast >/dev/null 2>&1 || fatal 'cast was not found in PATH'
[ -n "$PRIVATE_KEY" ] || fatal 'PRIVATE_KEY is required'
is_positive_integer "$POLL_SECONDS" || fatal 'POLL_SECONDS must be a positive integer'
is_positive_integer "$RETRY_SECONDS" || fatal 'RETRY_SECONDS must be a positive integer'
is_positive_integer "$MAX_CATCH_UP_ACTIONS" || fatal 'MAX_CATCH_UP_ACTIONS must be a positive integer'

if ! read_netting_address; then
    fatal "NETTING_ADDRESS is unset and no address was found in $NETTING_ADDRESS_FILE"
fi

signer=$(cast wallet address --private-key "$PRIVATE_KEY" 2>&1)
status=$?
[ "$status" -eq 0 ] || fatal "PRIVATE_KEY is invalid: $signer"

owner=$(cast call "$NETTING_ADDRESS" 'owner()(address)' --rpc-url "$RPC_URL" 2>&1)
status=$?
[ "$status" -eq 0 ] || fatal "cannot read Netting owner: $owner"

signer_lower=$(printf '%s' "$signer" | tr '[:upper:]' '[:lower:]')
owner_lower=$(printf '%s' "$owner" | tr '[:upper:]' '[:lower:]')
[ "$signer_lower" = "$owner_lower" ] || fatal "configured signer $signer is not Netting owner $owner"

log "NettedX keeper started; rpc=$RPC_URL netting=$NETTING_ADDRESS signer=$signer"

while :; do
    if process_due_actions; then
        sleep "$POLL_SECONDS"
    else
        sleep "$RETRY_SECONDS"
    fi
done
