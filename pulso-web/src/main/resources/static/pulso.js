const statusLabel = document.querySelector("#status");
const refreshButton = document.querySelector("#refresh");
const checkedAt = document.querySelector("#checked-at");
const web = document.querySelector("#web");
const worker = document.querySelector("#worker");
const zone = document.querySelector("#zone");
const latency = document.querySelector("#latency");
const timeFormat = new Intl.DateTimeFormat("es", { timeStyle: "medium" });
let nextRefresh;

function showStatus(state, label) {
    statusLabel.dataset.state = state;
    if (statusLabel.textContent !== label) {
        statusLabel.textContent = label;
    }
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
        const available = pulse.status === "UP";
        const time = new Date(pulse.checkedAt);
        checkedAt.dateTime = time.toISOString();
        checkedAt.textContent = timeFormat.format(time);
        web.textContent = pulse.webInstance;
        worker.textContent = pulse.worker?.instance ?? "—";
        zone.textContent = pulse.worker?.zone ?? "—";
        latency.textContent = pulse.elapsedMs + " ms";
        if (available) {
            showStatus("up", "Operativa");
        } else {
            showStatus("degraded", "Worker sin respuesta");
        }
    } catch {
        showStatus("offline", "Web sin respuesta");
        web.textContent = "—";
        worker.textContent = "—";
        zone.textContent = "—";
        latency.textContent = "—";
        checkedAt.removeAttribute("datetime");
        checkedAt.textContent = "—";
    } finally {
        refreshButton.disabled = false;
        nextRefresh = setTimeout(refresh, 3000);
    }
}

refreshButton.addEventListener("click", refresh);
refresh();
