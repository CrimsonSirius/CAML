rootProject.name = "CAML"

includeBuild("CAMLBuild/build-logic")

include("CAMLBackend", "CAMLUI", "CAMLLanguage", "CAMLBuild", "CAMLFront")
