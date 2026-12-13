const statusLabel = document.querySelector("#status");
const refreshButton = document.querySelector("#refresh");
const toggleRefreshButton = document.querySelector("#toggle-refresh");
const exportHistoryButton = document.querySelector("#export-history");
const checkedAt = document.querySelector("#checked-at");
const historyChart = document.querySelector("#history-chart");
const historySummary = document.querySelector("#history-summary");
const podCounts = document.querySelector("#pod-counts");
const trackCounts = document.querySelector("#track-counts");
const trackSummary = document.querySelector("#track-summary");
const selectedTrace = document.querySelector("#selected-trace");
const traceLink = document.querySelector("#trace-link");
const timeFormat = new Intl.DateTimeFormat("es", { timeStyle: "medium" });
const history = [];
const fields = new Map(
    ["web", "worker", "zone", "latency", "version", "revision", "circuit", "outcome"]
        .map(id => [id, document.getElementById(id)])
);
const outcomes = new Map([
    ["success", "Respuesta recibida"],
    ["timeout", "Tiempo de espera agotado"],
    ["http_error", "Error HTTP del worker"],
    ["invalid_response", "Respuesta inválida"],
    ["connection_error", "Error de conexión"],
    ["client_error", "Error del cliente HTTP"],
    ["circuit_open", "Consulta omitida por el circuito"],
    ["saturated", "Consulta omitida por el límite de concurrencia"],
    ["offline", "Web sin respuesta"]
]);
const circuitStates = new Map([
    ["CLOSED", "Cerrado"],
    ["OPEN", "Abierto"],
    ["HALF_OPEN", "Semiabierto"]
]);
let nextRefresh;
let autoRefresh = true;

function isSkipped(outcome) {
    return outcome === "circuit_open" || outcome === "saturated";
}

function showStatus(state, label) {
    statusLabel.dataset.state = state;
    if (statusLabel.textContent !== label) {
        statusLabel.textContent = label;
    }
}

function renderPulse(pulse) {
    const time = new Date(pulse.checkedAt);
    checkedAt.dateTime = time.toISOString();
    checkedAt.textContent = timeFormat.format(time);
    const values = {
        web: pulse.webInstance,
        worker: pulse.worker?.instance,
        zone: pulse.worker?.zone,
        latency: isSkipped(pulse.outcome) ? undefined : pulse.elapsedMs + " ms",
        version: pulse.worker?.version,
        revision: pulse.worker?.configRevision,
        circuit: circuitStates.get(pulse.circuitState),
        outcome: outcomes.get(pulse.outcome)
    };
    for (const [id, element] of fields) {
        element.textContent = values[id] ?? "—";
    }

    if (pulse.status === "UP") {
        showStatus("up", "Operativa");
    } else if (pulse.outcome === "saturated") {
        showStatus("degraded", "Límite de concurrencia alcanzado");
    } else if (pulse.circuitState === "OPEN") {
        showStatus("degraded", "Circuito abierto");
    } else {
        showStatus("degraded", "Worker sin respuesta");
    }
}

function renderHistory() {
    const maxLatency = Math.max(1, ...history.map(sample => sample.elapsedMs ?? 0));
    const counts = new Map();
    const tracks = new Map();
    let successful = 0;
    let skipped = 0;

    const bars = history.map(sample => {
        const hasTrace = typeof sample.traceId === "string" && /^[a-f0-9]{32}$/i.test(sample.traceId);
        const bar = document.createElement(hasTrace ? "a" : "div");
        bar.dataset.outcome = sample.outcome;
        bar.style.setProperty("--bar-height", Math.max(7, (sample.elapsedMs ?? 0) / maxLatency * 100) + "%");
        const time = timeFormat.format(sample.time);
        const timing = sample.elapsedMs == null ? "" : " · " + sample.elapsedMs + " ms";
        const instance = sample.worker ? " · " + sample.worker.instance : "";
        bar.title = time + " · " + (outcomes.get(sample.outcome) ?? "Consulta") + timing + instance;
        if (hasTrace) {
            bar.href = "http://localhost:16686/trace/" + sample.traceId;
            bar.target = "_blank";
            bar.rel = "noopener";
            bar.setAttribute("aria-label", "Abrir traza en Jaeger: " + bar.title);
        }

        if (sample.track) {
            const stats = tracks.get(sample.track) ?? { calls: 0, failures: 0, skipped: 0, totalMs: 0 };
            if (isSkipped(sample.outcome)) {
                stats.skipped++;
            } else {
                stats.calls++;
                stats.totalMs += sample.elapsedMs ?? 0;
                if (sample.outcome !== "success") {
                    stats.failures++;
                }
            }
            tracks.set(sample.track, stats);
        }

        if (isSkipped(sample.outcome)) {
            skipped++;
        }
        if (sample.worker) {
            successful++;
            const label = sample.worker.instance + " · " + (sample.worker.version ?? "sin versión");
            counts.set(label, {
                count: (counts.get(label)?.count ?? 0) + 1,
                revision: sample.worker.configRevision
            });
        }
        return bar;
    });

    historyChart.hidden = bars.length === 0;
    exportHistoryButton.disabled = bars.length === 0;
    historySummary.textContent = bars.length
        ? bars.length + " muestras · " + successful + " correctas · "
            + (bars.length - successful - skipped) + " fallidas · " + skipped + " omitidas"
        : "Sin consultas todavía";
    // Keep earlier links focusable while a new sample is added by the poller.
    const focusedLink = document.activeElement;
    const focusedTrace = historyChart.contains(focusedLink) ? focusedLink.href : null;
    historyChart.replaceChildren(...bars);
    if (focusedTrace) {
        bars.find(bar => bar.href === focusedTrace)?.focus({ preventScroll: true });
    }
    const latestTrace = history.findLast(sample => typeof sample.traceId === "string"
        && /^[a-f0-9]{32}$/i.test(sample.traceId));
    selectedTrace.hidden = !latestTrace;
    if (latestTrace) {
        traceLink.href = "http://localhost:16686/trace/" + latestTrace.traceId;
    }
    trackSummary.hidden = !tracks.has("canary");
    trackCounts.replaceChildren(...Array.from(tracks, ([track, stats]) => {
        const row = document.createElement("li");
        const label = track === "canary" ? "Canary" : "Estable";
        const average = stats.calls ? Math.round(stats.totalMs / stats.calls) + " ms" : "—";
        row.textContent = label + " · " + stats.failures + "/" + stats.calls + " fallidas · "
            + stats.skipped + " omitidas · media " + average;
        return row;
    }));
    podCounts.replaceChildren(...Array.from(counts, ([label, { count, revision }]) => {
        const row = document.createElement("li");
        const revisionLabel = revision == null ? "" : " · revisión " + revision;
        row.textContent = label + revisionLabel + " · " + count;
        return row;
    }));
}

function addSample(sample) {
    history.push(sample);
    if (history.length > 30) {
        history.shift();
    }
    renderHistory();
}

async function refresh() {
    clearTimeout(nextRefresh);
    refreshButton.disabled = true;

    try {
        const response = await fetch("/api/pulse", { signal: AbortSignal.timeout(4000) });
        if (!response.ok) {
            throw new Error("Error HTTP " + response.status);
        }

        const pulse = await response.json();
        renderPulse(pulse);
        addSample({
            time: new Date(pulse.checkedAt),
            webInstance: pulse.webInstance,
            elapsedMs: isSkipped(pulse.outcome) ? null : pulse.elapsedMs,
            outcome: pulse.outcome ?? (pulse.status === "UP" ? "success" : "invalid_response"),
            worker: pulse.worker,
            track: pulse.track,
            circuitState: pulse.circuitState,
            traceId: pulse.traceId
        });
    } catch {
        showStatus("offline", "Web sin respuesta");
        for (const element of fields.values()) {
            element.textContent = "—";
        }
        checkedAt.removeAttribute("datetime");
        checkedAt.textContent = "—";
        addSample({ time: new Date(), outcome: "offline" });
    } finally {
        refreshButton.disabled = false;
        if (autoRefresh) {
            nextRefresh = setTimeout(refresh, 3000);
        }
    }
}

function exportHistory() {
    const exportedAt = new Date();
    const data = JSON.stringify({ exportedAt, samples: history }, null, 2);
    const url = URL.createObjectURL(new Blob([data], { type: "application/json" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = "pulso-" + exportedAt.toISOString().replaceAll(":", "-") + ".json";
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
}

refreshButton.addEventListener("click", refresh);
toggleRefreshButton.addEventListener("click", () => {
    autoRefresh = !autoRefresh;
    toggleRefreshButton.textContent = autoRefresh ? "Pausar muestreo" : "Reanudar muestreo";
    clearTimeout(nextRefresh);
    if (autoRefresh && !refreshButton.disabled) {
        refresh();
    }
});
exportHistoryButton.addEventListener("click", exportHistory);
document.querySelector("#clear-history").addEventListener("click", () => {
    history.length = 0;
    renderHistory();
});
refresh();
