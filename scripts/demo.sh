#!/usr/bin/env bash
set -euo pipefail

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
experiments="$repo/k8s/experiments"
context=${PULSO_KUBE_CONTEXT:-minikube}

kube() { kubectl --context "$context" --namespace pulso "$@"; }

wait_until() {
    local limit=$1 start=$SECONDS
    shift
    until "$@"; do
        if (( SECONDS - start >= limit )); then
            printf 'Tiempo de espera agotado en el escenario.\n' >&2
            return 1
        fi
        sleep 1
    done
}

require_absent() {
    local existing
    existing=$(kube get "$1" --ignore-not-found -o name)
    if [[ -n $existing ]]; then
        printf 'Ya existe %s. Ejecuta el escenario en una instalación de demo libre.\n' "$existing" >&2
        return 1
    fi
}

worker_replicas() {
    kube get deployment/pulso-worker -o jsonpath='{.spec.replicas}'
}

start_forward() {
    forward_log="$temp/forward.log"
    kubectl --context "$context" --namespace pulso port-forward --address 127.0.0.1 \
        svc/pulso-web :8080 >"$forward_log" 2>&1 &
    forward_pid=$!
    wait_until 15 find_forward_port || { cat "$forward_log" >&2; return 1; }
}

find_forward_port() {
    kill -0 "$forward_pid" 2>/dev/null || return 1
    port=$(sed -n 's/^Forwarding from 127\.0\.0\.1:\([0-9][0-9]*\) -> 8080$/\1/p' "$forward_log")
    [[ -n $port ]]
}

pulse() {
    curl --fail --silent --show-error --max-time 5 "http://127.0.0.1:$port/api/pulse"
}

matches_pulse() {
    local filter=$1 response
    response=$(pulse) && jq -e "$filter" <<<"$response" >/dev/null
}

update_worker_config() {
    kube patch configmap pulso-worker --type merge --patch "$1" >/dev/null
}

cleanup() {
    local previous_status=$? failed=0
    trap - EXIT
    if [[ -n $forward_pid ]]; then
        kill "$forward_pid" 2>/dev/null || true
        wait "$forward_pid" 2>/dev/null || true
    fi
    if [[ $restore_canary_env == true ]]; then
        kube set env deployment/pulso-web PULSO_CANARY_URL- >/dev/null \
            && kube rollout status deployment/pulso-web --timeout=90s || failed=1
    fi
    if [[ $remove_canary == true ]]; then
        kube delete -f "$experiments/canary.yaml" --ignore-not-found --timeout=30s >/dev/null || failed=1
    fi
    if [[ $remove_load == true ]]; then
        kube delete job/pulso-load --ignore-not-found --timeout=30s >/dev/null || failed=1
    fi
    if [[ $remove_hpa == true ]]; then
        kube delete hpa/pulso-worker --ignore-not-found --timeout=30s >/dev/null || failed=1
    fi
    if [[ -n $restore_config ]]; then
        update_worker_config "$restore_config" || failed=1
    fi
    if [[ -n $restore_replicas ]]; then
        kube scale deployment/pulso-worker --replicas="$restore_replicas" >/dev/null \
            && kube rollout status deployment/pulso-worker --timeout=90s || failed=1
    fi
    rm -rf -- "$temp"
    if (( failed )); then
        printf 'Quedaron cambios por restaurar en el contexto %s.\n' "$context" >&2
        exit 1
    fi
    exit "$previous_status"
}

run_scenario() (
    scenario=$1
    forward_pid=""
    restore_replicas=""
    restore_config=""
    restore_canary_env=false
    remove_canary=false
    remove_load=false
    remove_hpa=false

    temp=$(mktemp -d)
    trap cleanup EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM

    printf '\nEscenario %s en %s/pulso\n' "$scenario" "$context"
    case "$scenario" in
        trace)
            start_forward
            wait_until 30 matches_pulse '.status == "UP" and ((.traceId // "") | test("^[a-fA-F0-9]{32}$"))'
            localhost_trace=$(pulse | jq -er '.traceId | select(test("^[a-fA-F0-9]{32}$"))')
            printf 'Traza en Jaeger: http://localhost:16686/trace/%s\n' "$localhost_trace"
            ;;
        fault)
            start_forward
            wait_until 30 matches_pulse '.status == "UP"'
            config=$(kube get configmap pulso-worker -o json)
            restore_config=$(jq -c '{data: {
                "pulso.demo-unavailable": .data["pulso.demo-unavailable"],
                "pulso.config-revision": .data["pulso.config-revision"]
            }}' <<<"$config")
            started=$SECONDS
            update_worker_config '{"data":{"pulso.demo-unavailable":"true","pulso.config-revision":"demo-fault"}}'
            wait_until 45 matches_pulse '.status == "DEGRADED" and .outcome == "http_error"'
            printf 'Falla visible en %s s.\n' "$((SECONDS - started))"
            wait_until 30 matches_pulse '.outcome == "circuit_open"'
            started=$SECONDS
            update_worker_config "$restore_config"
            wait_until 45 matches_pulse '.status == "UP"'
            restore_config=""
            printf 'Recuperación visible en %s s.\n' "$((SECONDS - started))"
            ;;
        scale)
            require_absent hpa/pulso-worker
            before=$(worker_replicas)
            restore_replicas=$before
            replicas=$((before + 2))
            kube scale deployment/pulso-worker --replicas="$replicas"
            kube rollout status deployment/pulso-worker --timeout=90s
            printf '%s réplicas disponibles.\n' "$replicas"
            ;;
        canary)
            require_absent deployment/pulso-worker-canary
            require_absent service/pulso-worker-canary
            deployment=$(kube get deployment/pulso-web -o json)
            jq -e 'all(.spec.template.spec.containers[] | select(.name == "app") | .env[]?;
                .name != "PULSO_CANARY_URL")' <<<"$deployment" >/dev/null || {
                printf 'La ruta canary ya está configurada en pulso-web.\n' >&2
                return 1
            }
            remove_canary=true
            kube create -f "$experiments/canary.yaml"
            kube rollout status deployment/pulso-worker-canary --timeout=90s
            restore_canary_env=true
            kube set env deployment/pulso-web PULSO_CANARY_URL=http://pulso-worker-canary:8081
            kube rollout status deployment/pulso-web --timeout=90s
            start_forward
            wait_until 30 matches_pulse '.track == "stable" and .status == "UP"'
            wait_until 30 matches_pulse '.track == "canary" and .status == "UP" and .worker.version == "v2"'
            printf 'Se observaron respuestas del canal estable y del canary v2.\n'
            ;;
        hpa)
            require_absent hpa/pulso-worker
            require_absent job/pulso-load
            kube top pods -l app=pulso-worker >/dev/null
            before=$(worker_replicas)
            if [[ $before != 2 ]]; then
                printf 'El escenario HPA parte de dos réplicas del worker.\n' >&2
                return 1
            fi
            restore_replicas=$before
            config=$(kube get configmap pulso-worker -o json)
            restore_config=$(jq -c '{data: {
                "pulso.demo-cpu-ms": .data["pulso.demo-cpu-ms"],
                "pulso.config-revision": .data["pulso.config-revision"]
            }}' <<<"$config")
            remove_hpa=true
            kube create -f "$experiments/hpa.yaml"
            update_worker_config '{"data":{"pulso.demo-cpu-ms":"80","pulso.config-revision":"demo-hpa"}}'
            remove_load=true
            kube create -f "$experiments/load.yaml"
            wait_until 125 hpa_scaled
            printf 'El HPA solicitó %s réplicas.\n' "$(worker_replicas)"
            kube rollout status deployment/pulso-worker --timeout=90s
            kube wait --for=condition=complete job/pulso-load --timeout=145s
            wait_until 120 hpa_scaled_down
            printf 'El HPA volvió a dos réplicas tras terminar la carga.\n'
            ;;
    esac
)

hpa_scaled() {
    local replicas
    replicas=$(worker_replicas) && [[ $replicas =~ ^[34]$ ]]
}

hpa_scaled_down() {
    local replicas
    replicas=$(worker_replicas) && [[ $replicas == 2 ]]
}

case "${1:-}" in
    trace|fault|scale|canary|hpa)
        run_scenario "$1"
        ;;
    all)
        for scenario in trace fault scale canary hpa; do
            run_scenario "$scenario"
        done
        ;;
    *)
        printf 'Uso: %s {trace|fault|scale|canary|hpa|all}\n' "$0" >&2
        exit 2
        ;;
esac
