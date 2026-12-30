pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx (offline neural TTS) is not on Maven Central; its Android AAR comes straight
        // from the project's GitHub release, pinned by version in libs.versions.toml.
        exclusiveContent {
            forRepository {
                ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
                    name = "sherpa-onnx GitHub releases"
                    patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("com.k2fsa", "sherpa-onnx-static-link-onnxruntime") }
        }
    }
}

rootProject.name = "ZenRead"

include(":app")
include(":core:common")
include(":core:model")
include(":core:database")
include(":core:datastore")
include(":core:network")
include(":core:designsystem")
include(":reader:engine")
include(":reader:comic")
include(":data:library")
include(":data:sync")
include(":feature:library")
include(":feature:reader")
include(":feature:notes")
include(":feature:settings")
include(":data:translate")
include(":data:tts")
include(":data:ai")
include(":data:fonts")
include(":feature:fonts")
include(":feature:ttsvoices")
include(":feature:textrules")
include(":feature:pdftext")

include(":data:stats")
include(":feature:stats")

include(":feature:quotecard")

include(":feature:widget")

include(":feature:highlightchat")
include(":data:review")
include(":data:feeds")
include(":feature:feeds")
include(":feature:review")
