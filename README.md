<div align="center">
  <img width="160" height="160" src="crow.jpg">
  <h1>AnimeAV1 Lite</h1>
  <p>Anime, películas y OVAs en español para Cloudstream 3.</p>

  <div align="center">
    <img alt="Cloudstream" src="https://img.shields.io/badge/Cloudstream-3-a855f7?style=flat-square">
    <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Android-a855f7?style=flat-square">
    <img alt="Android" src="https://img.shields.io/badge/Android-5.0%2B-a855f7?style=flat-square">
    <img alt="Licencia" src="https://img.shields.io/badge/Licencia-MIT-a855f7?style=flat-square">
    <img alt="Último commit" src="https://img.shields.io/github/last-commit/Jeishoon-bit/AnimeAV1-Lite-CS?color=a855f7&style=flat-square">
    <img alt="Estrellas" src="https://img.shields.io/github/stars/Jeishoon-bit/AnimeAV1-Lite-CS?color=a855f7&style=flat-square">
  </div>
</div>

---

Extensión de **AnimeAV1** para **Cloudstream 3**, pensada para televisores y equipos con poca memoria. Carga rápido, usa pocos recursos y añade datos de AniList.

## Características

- **Catálogo completo**: últimos añadidos, en emisión, populares, películas, OVAs y especiales.
- **Géneros agrupados**: acción, fantasía, romance, ciencia ficción, drama y misterio sin llenar la pantalla de filas.
- **Todos los episodios**: lee la lista completa del sitio, sin el límite de 50 del DOM.
- **AniList**: portadas en alta resolución, banner, sinopsis, puntuación, año y cuenta atrás del próximo episodio.
- **Audio SUB y DUB**: cada servidor aparece etiquetado con su audio.
- **Límite de 6 extractores**: nunca hay más de 6 resolviendo enlaces a la vez, para no saturar equipos lentos.
- **Sin cuentas ni anuncios**: no pide registro ni guarda datos.

## Instalar en Cloudstream

En **Cloudstream** → **Ajustes** → **Extensiones** → **Añadir repositorio**, pega esta URL:

```text
https://raw.githubusercontent.com/Jeishoon-bit/AnimeAV1-Lite-CS/main/repo.json
```

También puedes abrirla con el enlace directo:

```text
cloudstreamrepo://raw.githubusercontent.com/Jeishoon-bit/AnimeAV1-Lite-CS/main/repo.json
```

`Código corto:` **anilitecs**

## Compilar

Necesitas el SDK de Android y Java 17.

```bash
gradle make makePluginsJson
```

El plugin queda en `AnimeAV1/build/AnimeAV1.cs3` y el índice en `build/plugins.json`. El flujo de GitHub Actions hace lo mismo y publica ambos en la rama `builds`.

## Datos

La app usa [AniList](https://anilist.co) para portadas, sinopsis y próximo episodio. El resto de los datos viene de AnimeAV1, que entrega fichas y enlaces en formato JSON.

## Licencia

[MIT](LICENSE)

## Comentarios

¿Un error o una idea? Abre un [issue](https://github.com/Jeishoon-bit/AnimeAV1-Lite-CS/issues). Si quieres cambiar el código, haz un fork y manda un pull request.
