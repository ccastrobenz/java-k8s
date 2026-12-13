const statusLabel = document.querySelector("#status");
const refreshButton = document.querySelector("#refresh");
const checkedAt = document.querySelector("#checked-at");
const historyChart = document.querySelector("#history-chart");
const historySummary = document.querySelector("#history-summary");
const podCounts = document.querySelector("#pod-counts");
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
    ["offline", "Web sin respuesta"]
]);
const circuitStates = new Map([
    ["CLOSED", "Cerrado"],
    ["OPEN", "Abierto"],
    ["HALF_OPEN", "Semiabierto"]
]);
let nextRefresh;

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
        latency: pulse.outcome === "circuit_open" ? undefined : pulse.elapsedMs + " ms",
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
    } else if (pulse.circuitState === "OPEN") {
        showStatus("degraded", "Circuito abierto");
    } else {
        showStatus("degraded", "Worker sin respuesta");
    }
}

function renderHistory() {
    const maxLatency = Math.max(1, ...history.map(sample => sample.elapsedMs ?? 0));
    const counts = new Map();
    let successful = 0;
    let skipped = 0;

    const bars = history.map(sample => {
        const bar = document.createElement("div");
        bar.dataset.outcome = sample.outcome;
        bar.style.setProperty("--bar-height", Math.max(7, (sample.elapsedMs ?? 0) / maxLatency * 100) + "%");
        const time = timeFormat.format(sample.time);
        const timing = sample.elapsedMs == null ? "" : " · " + sample.elapsedMs + " ms";
        const instance = sample.worker ? " · " + sample.worker.instance : "";
        bar.title = time + " · " + (outcomes.get(sample.outcome) ?? "Consulta") + timing + instance;

        if (sample.outcome === "circuit_open") {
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
    historyChart.replaceChildren(...bars);
    historySummary.textContent = bars.length
        ? bars.length + " muestras · " + successful + " correctas · "
            + (bars.length - successful - skipped) + " fallidas · " + skipped + " omitidas"
        : "Sin consultas todavía";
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
            elapsedMs: pulse.outcome === "circuit_open" ? null : pulse.elapsedMs,
            outcome: pulse.outcome ?? (pulse.status === "UP" ? "success" : "invalid_response"),
            worker: pulse.worker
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
        nextRefresh = setTimeout(refresh, 3000);
    }
}

refreshButton.addEventListener("click", refresh);
document.querySelector("#clear-history").addEventListener("click", () => {
    history.length = 0;
    renderHistory();
});
refresh();
