import AVFoundation
import Capacitor
import ImageIO
import Photos
import UIKit
import UniformTypeIdentifiers

@objc(MediaSharePlugin)
final class MediaSharePlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "MediaSharePlugin"
    let jsName = "MediaShare"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "shareFile", returnType: CAPPluginReturnPromise)
    ]

    @objc func shareFile(_ call: CAPPluginCall) {
        guard let path = call.getString("path"), let file = SharedMediaCache.fileURL(path) else {
            call.reject("Expected a file directly inside the share cache.", "INVALID_INPUT")
            return
        }

        Task { @MainActor in
            let resourceType = await MediaPhotoImport.resourceType(for: file)
            guard let presenter = bridge?.viewController, presenter.viewIfLoaded?.window != nil,
                  presenter.presentedViewController == nil else {
                call.reject("Could not open the share sheet.", "SHARE_UNAVAILABLE")
                return
            }

            let photosActivity = resourceType.map {
                SaveToPhotosActivity(
                    file: file,
                    resourceType: $0,
                    title: call.getString("saveTitle") ?? "Save to Photos"
                )
            }
            let controller = UIActivityViewController(
                activityItems: [file],
                applicationActivities: photosActivity.map { [$0] }
            )
            if let title = call.getString("title") {
                controller.setValue(title, forKey: "subject")
            }
            if photosActivity != nil {
                controller.excludedActivityTypes = [.saveToCameraRoll]
            }
            controller.completionWithItemsHandler = { [weak presenter] _, completed, _, shareError in
                if let failure = photosActivity?.failure {
                    if let presenter {
                        self.showPhotosError(failure, call: call, presenter: presenter)
                    }
                    call.resolve(["savedToPhotos": false])
                } else if let shareError {
                    call.reject("Error sharing item", "SHARE_FAILED", shareError)
                } else if completed {
                    call.resolve(["savedToPhotos": photosActivity?.saved == true])
                } else {
                    call.reject("Share canceled", "SHARE_CANCELED")
                }
            }

            setCenteredPopover(controller)
            presenter.present(controller, animated: true)
        }
    }

    @MainActor
    private func showPhotosError(
        _ failure: MediaPhotoImport.Failure,
        call: CAPPluginCall,
        presenter: UIViewController
    ) {
        let message = failure.code == "DENIED"
            ? call.getString("accessDeniedMessage")
            : call.getString("saveFailedMessage")
        let alert = UIAlertController(
            title: call.getString("saveTitle") ?? "Save to Photos",
            message: message ?? failure.message,
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: call.getString("dismissTitle") ?? "OK", style: .cancel))
        presenter.present(alert, animated: true)
    }
}

private final class SaveToPhotosActivity: UIActivity {
    private let file: URL
    private let resourceType: PHAssetResourceType
    private let title: String
    private(set) var failure: MediaPhotoImport.Failure?
    private(set) var saved = false

    init(file: URL, resourceType: PHAssetResourceType, title: String) {
        self.file = file
        self.resourceType = resourceType
        self.title = title
        super.init()
    }

    override class var activityCategory: UIActivity.Category { .action }
    override var activityType: UIActivity.ActivityType? {
        UIActivity.ActivityType("io.6529.save-to-photos")
    }
    override var activityTitle: String? { title }
    override var activityImage: UIImage? { UIImage(systemName: "photo.on.rectangle") }

    override func canPerform(withActivityItems activityItems: [Any]) -> Bool {
        activityItems.contains { ($0 as? URL) == file }
    }

    override func perform() {
        Task { @MainActor in
            failure = await MediaPhotoImport.save(file, as: resourceType)
            saved = failure == nil
            activityDidFinish(saved)
        }
    }
}

enum SharedMediaCache {
    static func fileURL(_ path: String) -> URL? {
        guard let url = URL(string: path), url.isFileURL,
              url.host == nil || url.host == "localhost" || url.host == "",
              let cache = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return nil
        }

        let shareFolder = cache.resolvingSymlinksInPath()
            .appendingPathComponent("share-temp", isDirectory: true)
        let file = url.resolvingSymlinksInPath().standardizedFileURL
        guard file.deletingLastPathComponent().path == shareFolder.path,
              (try? file.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true else {
            return nil
        }
        return file
    }
}

enum MediaPhotoImport {
    struct Failure {
        let code: String
        let message: String
        let error: Error?
    }

    private static let imageTypes: Set<UTType> = [.png, .jpeg, .gif, .heic, .heif, .tiff, .bmp]
    private static let movieExtensions: Set<String> = ["mov", "mp4", "m4v"]

    static func imageType(_ file: URL) -> UTType? {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, nil),
              let identifier = CGImageSourceGetType(source) else {
            return nil
        }
        return UTType(identifier as String)
    }

    static func resourceType(for file: URL) async -> PHAssetResourceType? {
        if let type = imageType(file), imageTypes.contains(type) {
            return .photo
        }

        guard movieExtensions.contains(file.pathExtension.lowercased()) else { return nil }
        let asset = AVURLAsset(url: file)
        guard (try? await asset.load(.isPlayable)) == true,
              let tracks = try? await asset.loadTracks(withMediaType: .video),
              !tracks.isEmpty else {
            return nil
        }
        return .video
    }

    static func save(_ file: URL, as resourceType: PHAssetResourceType) async -> Failure? {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else {
            return Failure(code: "DENIED", message: "Photos access was denied.", error: nil)
        }

        do {
            try await PHPhotoLibrary.shared().performChanges {
                PHAssetCreationRequest.forAsset().addResource(with: resourceType, fileURL: file, options: nil)
            }
            return nil
        } catch {
            return Failure(code: "IO_ERROR", message: "Could not save to Photos.", error: error)
        }
    }
}
