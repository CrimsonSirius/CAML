rootProject.name = "CAML"

includeBuild("CAMLVersion/build-logic")

include("CAMLBackend", "CAMLUI", "CAMLLanguage", "CAMLVersion", "CAMLFront")
