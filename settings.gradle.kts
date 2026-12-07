rootProject.name = "CAML"

includeBuild("build-logic")

include("CAMLBackend", "CAMLUI", "CAMLLanguage", "CAMLVersion", "CAMLFront")
