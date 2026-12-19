package app.obsi.core.obsidian

import app.obsi.core.data.AppSettings

/**
 * The clipper templates that ship with each app (assets/default_clipper_settings.json). They name no vault,
 * and save in the app's own Obsi folder: "Obsi/<App>" in the file, moved to the folder you renamed it to.
 */
object BundledTemplates {
    fun apply(text: String, s: AppSettings): AppSettings {
        val out = ClipperImport.apply(text, s)
        val shipped = ObsiFolder.of(AppSettings())
        val mine = ObsiFolder.of(out)
        if (shipped == mine) return out
        return out.copy(templates = out.templates.map { if (it.path.trim('/') == shipped) it.copy(path = mine) else it })
    }
}
