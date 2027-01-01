# Hora menos en Canarias

Planificador de viajes entre islas desarrollado para mi TFG. Se eligen las islas que se quieren visitar, las noches mínimas en cada una y los medios de transporte que acepta cada pasajero, y la aplicación propone hasta tres alternativas en ferri y avión.

- `frontend`: interfaz en React y TypeScript.
- `backend`: API REST en Spring Boot y Java 21.

## Arrancar en local con Docker

Solo hace falta tener instalado [Docker Desktop](https://www.docker.com/products/docker-desktop/). No hay que instalar Java, Maven ni Node.js.

1. Descarga el proyecto desde GitHub (**Code → Download ZIP**) y descomprímelo, o clónalo con Git.
2. Abre Docker Desktop y espera a que indique que está en funcionamiento.
3. Abre el **Símbolo del sistema (CMD)**: pulsa `Windows + R`, escribe `cmd` y pulsa Intro.
4. Entra en la carpeta del proyecto, la que contiene el archivo `docker-compose.yml`:

   ```bat
   cd /d C:\ruta\hora-menos-en-canarias
   ```

5. Levanta la aplicación:

   ```bat
   docker compose up --build -d
   ```

6. Abre <http://localhost:8080> en el navegador.

La primera vez tarda unos minutos, porque descarga las imágenes y compila el proyecto. Si la página no carga justo al terminar, espera unos segundos y actualízala.

### Detener la aplicación

```bat
docker compose down
```

Las cuentas y los viajes se guardan en una base de datos MySQL, que Docker arranca junto con la aplicación, y se conservan en un volumen de Docker. Para volver a arrancar, repite el paso 5.

### Si algo falla

| Problema | Solución |
| --- | --- |
| `failed to connect to the Docker API` o `dockerDesktopLinuxEngine` | Docker Desktop no está iniciado. Ábrelo, espera a que arranque y repite el comando. |
| `port is already allocated` | Otro programa usa el puerto 8080. Ejecuta `set PUERTO=8090`, repite el paso 5 y abre <http://localhost:8090>. |
| La página no responde | Consulta los mensajes con `docker compose logs app`. |

## Datos de transporte

Los horarios de ferri se obtienen al arrancar de un catálogo público. Si no está disponible, se usa la copia incluida en `backend/src/main/resources`. Los vuelos son simulados: usan horarios de referencia, no reales. La previsión meteorológica procede de [Open-Meteo](https://open-meteo.com/).

El inicio de sesión y la recuperación de contraseña con Google no están configurados en la versión local. El registro con correo y contraseña funciona con normalidad.

## Pruebas

Son opcionales y no hacen falta para usar la aplicación. Las del backend necesitan Java 21 y Maven:

```bat
cd backend
mvn test
```

Las del frontend necesitan Node.js 22.12 o posterior:

```bat
cd frontend
npm ci
npm test
```
