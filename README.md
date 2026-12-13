# Pulso

Pulso es una demo de dos microservicios en **Java 25 y Spring Boot 4.2.0**. El panel muestra qué pod respondió, cuánto tardó la consulta y qué ocurre cuando el worker deja de estar disponible. Usa Spring Cloud 2026.0.0, que incluye Spring Cloud Kubernetes 5.1.0.

| Servicio | Puerto | Función |
| --- | --- | --- |
| `pulso-web` | 8080 | Sirve el panel y consulta al worker por HTTP en `GET /api/pulse`. |
| `pulso-worker` | 8081 | Devuelve el nombre de su pod, la zona y la hora en `GET /api/heartbeat`. |

Si el worker falla, `/api/pulse` responde con HTTP 200 y `status: DEGRADED`. El panel sigue disponible y consulta cada tres segundos. Los dos servicios publican probes de Actuator para que Kubernetes gestione su arranque, disponibilidad y reinicio.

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
docker build -t pulso-worker:local --build-arg SERVICE=pulso-worker .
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
| `pulso-worker` | `pulso.zone` | `Demo Kubernetes` |

El servicio web valida la URL HTTP o HTTPS y los tiempos de espera al arrancar. Para aplicar cambios a las propiedades del cliente, vuelve a aplicar los manifiestos y reinicia el Deployment `pulso-web`.

Para ver un cambio en el panel, edita `pulso.zone` en `k8s/kustomization.yaml`, aplica los manifiestos y reinicia el worker. La configuración se carga al arrancar cada pod.

```bash
kubectl --context minikube apply -k k8s
kubectl --context minikube -n pulso rollout restart deployment/pulso-worker
```

## Métricas y pruebas

Actuator publica en el puerto de gestión `8082` el temporizador `pulso.worker.request`. Cuenta las consultas y registra su duración. La etiqueta `outcome` distingue `success`, `timeout`, `http_error`, `invalid_response`, `connection_error` y `client_error`. Cada valor aparece después de la primera consulta con ese resultado.

En Minikube, abre una terminal para acceder al puerto de gestión del pod web:

```bash
kubectl --context minikube -n pulso port-forward deployment/pulso-web 8082:8082
```

Tras consultar el panel, puedes filtrar los tiempos de espera:

```bash
curl 'http://localhost:8082/actuator/metrics/pulso.worker.request?tag=outcome:timeout'
```

Las pruebas de `pulso-web` usan MockMvc y simulan las respuestas HTTP del worker. Cubren éxito, timeout, recuperación y respuestas inválidas.

```bash
mvn -pl pulso-web test
```
