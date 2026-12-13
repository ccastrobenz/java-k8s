# Pulso

Pulso es una demo de dos microservicios en **Java 25 y Spring Boot 4.2.0**. El panel muestra qué pod respondió, cuánto tardó la consulta y qué ocurre cuando el worker deja de estar disponible. Usa Spring Cloud 2026.0.0, que incluye Spring Cloud Kubernetes 5.1.0.

| Servicio | Puerto | Función |
| --- | --- | --- |
| `pulso-web` | 8080 | Sirve el panel y consulta al worker por HTTP en `GET /api/pulse`. |
| `pulso-worker` | 8081 | Devuelve el nombre de su pod, la zona y la hora en `GET /api/heartbeat`. |

Si el worker falla, `/api/pulse` responde con HTTP 200 y `status: DEGRADED`. El panel sigue disponible y consulta tres segundos después de cada respuesta. El navegador guarda las últimas 30 muestras mientras la página permanezca abierta y cuenta las respuestas por pod y versión. Puedes pausar el muestreo automático, consultar manualmente con **Actualizar** y descargar las muestras en JSON desde el historial. Los dos servicios publican probes de Actuator para que Kubernetes gestione su arranque, disponibilidad y reinicio.

## Ejecutar en local

Con JDK 25 y Maven 3.9 o superior, desde la raíz del repositorio:

```bash
mvn package
```

En dos terminales:

```bash
java -jar pulso-worker/target/pulso-worker.jar
```

```bash
java -jar pulso-web/target/pulso-web.jar
```

Abre [localhost:8080](http://localhost:8080).

## Ejecutar en Minikube

Con Docker, un perfil de Minikube en ejecución y el contexto `minikube` disponible, construye y carga las imágenes con los JAR del paso anterior:

```bash
docker build -t pulso-web:local --build-arg SERVICE=pulso-web .
docker build -t pulso-worker:local --build-arg SERVICE=pulso-worker --build-arg SERVICE_VERSION=v1 .
minikube image load pulso-web:local
minikube image load pulso-worker:local
kubectl --context minikube apply -k k8s
kubectl --context minikube -n pulso rollout status deployment/pulso-worker
kubectl --context minikube -n pulso rollout status deployment/pulso-web
kubectl --context minikube -n pulso port-forward svc/pulso-web 8080:8080
```

Abre [localhost:8080](http://localhost:8080) con el port-forward activo. El worker arranca con dos réplicas. El Service de Kubernetes puede enviar cada consulta a cualquiera de ellas, por lo que el nombre del pod puede cambiar entre actualizaciones.

Para observar cómo se degrada y se recupera el panel, ejecuta la primera orden, mira el resultado en el navegador y luego ejecuta la segunda:

```bash
kubectl --context minikube -n pulso scale deployment/pulso-worker --replicas=0
kubectl --context minikube -n pulso scale deployment/pulso-worker --replicas=2
```

## ConfigMaps

El perfil `kubernetes` activa `spring.config.import: "kubernetes:"` en ambos servicios. Spring Cloud Kubernetes usa el cliente Fabric8 para leer por nombre el ConfigMap que coincide con `spring.application.name`. Cada cuenta de servicio tiene permiso `get` sobre su propio ConfigMap. El tráfico HTTP entre servicios usa el DNS interno del clúster. [Referencia de Spring Cloud Kubernetes](https://docs.spring.io/spring-cloud-kubernetes/reference/property-source-config/configmap-propertysource.html)

| ConfigMap | Propiedad | Valor inicial |
| --- | --- | --- |
| `pulso-web` | `pulso.worker-url` | `http://pulso-worker:8081` |
| `pulso-web` | `pulso.worker-connect-timeout` | `700ms` |
| `pulso-web` | `pulso.worker-read-timeout` | `1s` |
| `pulso-web` | `pulso.worker-max-concurrent-calls` | `8` |
| `pulso-worker` | `pulso.zone` | `Demo Kubernetes` |
| `pulso-worker` | `pulso.config-revision` | `r1` |
| `pulso-worker` | `pulso.demo-delay-ms` | `0` |
| `pulso-worker` | `pulso.demo-unavailable` | `false` |
| `pulso-worker` | `pulso.demo-cpu-ms` | `0` |

El servicio web valida la URL HTTP o HTTPS, los tiempos de espera y el límite de concurrencia al arrancar. Para aplicar cambios a las propiedades del cliente, vuelve a aplicar los manifiestos y reinicia el Deployment `pulso-web`.

### Recargar el ConfigMap del worker

El worker usa el modo `polling` de Spring Cloud Kubernetes cada cinco segundos. La estrategia `refresh` actualiza el bean de configuración sin reiniciar los pods. Este mecanismo está deprecado y se usa aquí para la demo, ya que permite conservar el permiso `get` sobre un único ConfigMap. Cada réplica se actualiza en su siguiente ciclo. La revisión es una etiqueta que se cambia junto con la configuración. Usa los valores explícitos de la tabla para restablecer ajustes. [Referencia de recarga de Spring Cloud Kubernetes](https://docs.spring.io/spring-cloud-kubernetes/reference/property-source-config/propertysource-reload.html)

```bash
kubectl --context minikube -n pulso patch configmap pulso-worker --type merge \
  -p '{"data":{"pulso.zone":"Zona Norte","pulso.config-revision":"r2"}}'
```

### Simular una falla y observar el circuito

Los manifiestos de la demo activan el perfil `demo` en el worker. Al ejecutar en local, puedes activarlo con `--spring.profiles.active=demo`. Con este perfil, `pulso.demo-unavailable=true` devuelve HTTP 503 y tiene prioridad sobre el retraso. En ambos casos, los endpoints de salud del worker siguen disponibles.

Introduce un retraso superior al timeout de lectura de un segundo:

```bash
kubectl --context minikube -n pulso patch configmap pulso-worker --type merge \
  -p '{"data":{"pulso.demo-delay-ms":"1500","pulso.config-revision":"r3"}}'
```

Con tres fallos consecutivos, el circuito de `pulso-web` se abre por ocho segundos. El panel indica qué consultas omitió. Al terminar ese período, la siguiente consulta comprueba si el worker se recuperó. Un éxito cierra el circuito y un fallo lo vuelve a abrir.

```bash
kubectl --context minikube -n pulso patch configmap pulso-worker --type merge \
  -p '{"data":{"pulso.demo-delay-ms":"0","pulso.demo-unavailable":"false","pulso.config-revision":"r4"}}'
```

### Observar un rolling update

Con el panel abierto, construye y carga una segunda imagen etiquetada. La versión va incluida en la imagen. El Deployment reemplaza una réplica a la vez y espera que cada pod nuevo se mantenga disponible durante cinco segundos antes de continuar. En el historial se ven las versiones que atendieron consultas durante la transición.

```bash
docker build -t pulso-worker:v2 --build-arg SERVICE=pulso-worker --build-arg SERVICE_VERSION=v2 .
minikube image load pulso-worker:v2
kubectl --context minikube -n pulso set image deployment/pulso-worker app=pulso-worker:v2
kubectl --context minikube -n pulso rollout status deployment/pulso-worker
```

### Limitar consultas simultáneas

Cada pod web admite hasta ocho consultas simultáneas por canal de forma predeterminada. Si todos los cupos están ocupados, `/api/pulse` devuelve HTTP 200 con `status: DEGRADED` y `outcome: saturated`. El panel cuenta esa muestra como omitida y el circuito conserva su estado. Ajusta `pulso.worker-max-concurrent-calls` en el ConfigMap de `pulso-web` y reinicia su Deployment para cambiar el límite.

## Métricas y pruebas

Actuator publica en el puerto de gestión `8082` el temporizador `pulso.worker.request`. Cuenta las consultas y registra su duración. La etiqueta `outcome` distingue `success`, `timeout`, `http_error`, `invalid_response`, `connection_error`, `client_error`, `circuit_open` y `saturated`. Los dos últimos corresponden a consultas omitidas. Cada valor aparece después de la primera consulta con ese resultado. La etiqueta `track` separa el canal `stable` del `canary`.

El indicador `pulso.worker.inflight` muestra cuántos cupos están ocupados por canal. El contador `pulso.worker.circuit.transitions` registra cada transición con las etiquetas `track`, `from` y `to`. Cada cambio de estado también aparece una vez en los logs del pod web.

En Minikube, abre una terminal para acceder al puerto de gestión del pod web:

```bash
kubectl --context minikube -n pulso port-forward deployment/pulso-web 8082:8082
```

Tras consultar el panel, puedes filtrar los tiempos de espera:

```bash
curl 'http://localhost:8082/actuator/metrics/pulso.worker.request?tag=outcome:timeout'
```

Las pruebas de `pulso-web` usan MockMvc y simulan las respuestas HTTP del worker. Cubren éxito, timeout, recuperación, respuestas inválidas, apertura del circuito, enrutamiento canary y saturación.

```bash
mvn -pl pulso-web test
```

## Experimentos

Los manifiestos de esta sección se aplican de forma independiente al despliegue base.

### Trazas con Jaeger

Aplica el colector y configura ambos servicios para enviar trazas por OTLP. Para la demo se muestrea el 100 % de las solicitudes. Jaeger conserva las trazas en memoria. [Trazas en Spring Boot](https://docs.spring.io/spring-boot/reference/actuator/tracing.html) · [Jaeger](https://www.jaegertracing.io/docs/2.23/getting-started/)

```bash
kubectl --context minikube apply -f k8s/experiments/jaeger.yaml
kubectl --context minikube -n pulso rollout status deployment/jaeger
kubectl --context minikube -n pulso set env deployment/pulso-web deployment/pulso-worker \
  PULSO_TRACE_SAMPLING=1 OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://jaeger:4318/v1/traces
kubectl --context minikube -n pulso rollout status deployment/pulso-web
kubectl --context minikube -n pulso rollout status deployment/pulso-worker
kubectl --context minikube -n pulso port-forward svc/jaeger 16686:16686
```

Vuelve a abrir el port-forward web si se cerró durante el reinicio. Haz clic en una barra del historial con traza o en **Abrir traza en Jaeger**. Una consulta normal registra el salto web → worker. Cuando el circuito omite la llamada, la traza de esa consulta queda en el servicio web. Para exportar también desde un canary levantado manualmente, configura las mismas variables en su Deployment.

Cuando termines, retira las variables de los Deployments configurados y elimina Jaeger:

```bash
kubectl --context minikube -n pulso set env deployment/pulso-web deployment/pulso-worker \
  PULSO_TRACE_SAMPLING- OTEL_EXPORTER_OTLP_TRACES_ENDPOINT-
kubectl --context minikube delete -f k8s/experiments/jaeger.yaml
```

### Canary y HPA

- **Canary.** Carga `pulso-worker:v2` siguiendo los pasos de *rolling update*, sin ejecutar `set image` sobre el Deployment estable. El guion crea un Deployment y un Service para `v2` y reserva una de cada cinco consultas del servicio web para ese canal. En el historial aparecen los fallos, las omisiones y la latencia media de cada canal. Cada canal tiene su propio circuito.
- **HPA.** Habilita Metrics Server con `minikube addons enable metrics-server` y espera a que `kubectl --context minikube -n pulso top pods` muestre métricas. El guion activa una carga de CPU acotada en el worker durante un Job de 100 segundos y comprueba que el HPA solicite más de dos réplicas y vuelva a dos. El objetivo es 60 % del CPU solicitado por el worker, con un máximo de cuatro réplicas. [Horizontal Pod Autoscaler](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/)

### Guion de demo

Con la instalación de demo activa y `kubectl`, `curl` y `jq` disponibles, ejecuta el escenario deseado desde la raíz:

```bash
./scripts/demo.sh trace
./scripts/demo.sh fault
./scripts/demo.sh scale
./scripts/demo.sh canary
./scripts/demo.sh hpa
```

`trace` requiere Jaeger configurado. `canary` requiere la imagen `pulso-worker:v2`. `hpa` requiere Metrics Server. `./scripts/demo.sh all` ejecuta los cinco en orden y necesita todos los prerrequisitos. El guion usa el namespace `pulso` y el contexto `minikube` por defecto. Puedes indicar otro contexto de demo con `PULSO_KUBE_CONTEXT`.

El guion comprueba el resultado de cada escenario, muestra los tiempos del escenario de falla y restaura los campos del ConfigMap, el número de réplicas y la ruta canary que modifica. También elimina los recursos temporales que crea al terminar o al interrumpirlo con Ctrl+C.
