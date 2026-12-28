import Capacitor
import UniformTypeIdentifiers

@objc(ArtworkPhotosPlugin)
final class ArtworkPhotosPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "ArtworkPhotosPlugin"
    let jsName = "ArtworkPhotos"
    let pluginMethods: [CAPPluginMethod] = [CAPPluginMethod(name: "saveImage", returnType: CAPPluginReturnPromise)]

    @objc func saveImage(_ call: CAPPluginCall) {
        guard let path = call.getString("path"), let file = SharedMediaCache.fileURL(path),
              file.pathExtension.lowercased() == "png", MediaPhotoImport.imageType(file) == .png else {
            call.reject("Expected a PNG in the artwork cache.", "INVALID_INPUT")
            return
        }

        Task {
            if let failure = await MediaPhotoImport.save(file, as: .photo) {
                call.reject(failure.message, failure.code, failure.error)
            } else {
                call.resolve()
            }
        }
    }
}
