//
//  ViewsComponentsImagePicker.swift
//  Clearlist
//
//  The one camera / photo-library picker used by item photos, text scanning
//  and receipt scanning. The caller dismisses it (it reports nil on cancel).
//  `ImageSourcePicker` is the matching "choose a photo" screen.
//

#if canImport(UIKit)
import SwiftUI

struct ImagePickerView: UIViewControllerRepresentable {
    var sourceType: UIImagePickerController.SourceType = .photoLibrary
    let onImage: (UIImage?) -> Void

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        // An unavailable source (no camera: Simulator, some iPads, restrictions) raises an
        // Objective-C exception that kills the app; fall back to the photo library.
        picker.sourceType    = UIImagePickerController.isSourceTypeAvailable(sourceType) ? sourceType : .photoLibrary
        picker.allowsEditing = false
        picker.delegate      = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onImage: onImage) }

    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let onImage: (UIImage?) -> Void
        init(onImage: @escaping (UIImage?) -> Void) { self.onImage = onImage }

        func imagePickerController(_ picker: UIImagePickerController,
                                   didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            onImage(info[.originalImage] as? UIImage)
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { onImage(nil) }
    }
}

/// The "where's the photo?" screen shared by list scanning and receipt scanning:
/// camera (when available), photo library and, optionally, Files.
struct ImageSourcePicker: View {
    let title: String
    let message: String
    let accentColor: Color
    let cameraTitle: String
    let libraryTitle: String
    /// Adds an "Import from Files" option when set.
    var onFiles: (() -> Void)? = nil
    /// A fourth way in that needs no photo (Enter Bill Manually), with its identifier.
    var manualTitle: String? = nil
    var manualIdentifier: String? = nil
    var onManual: (() -> Void)? = nil
    let onPick: (UIImagePickerController.SourceType) -> Void

    var body: some View {
        VStack(spacing: 32) {
            Spacer()

            Image(systemName: "doc.text.viewfinder")
                .appFont(size: 64)
                .foregroundStyle(accentColor)

            VStack(spacing: 8) {
                Text(title)
                    .appFont(size: 24, weight: .bold)
                Text(message)
                    .appFont(size: 16)
                    .foregroundStyle(Theme.current.textSecondary)
                    .multilineTextAlignment(.center)
            }

            VStack(spacing: 12) {
                if UIImagePickerController.isSourceTypeAvailable(.camera) {
                    ImageSourceButton(cameraTitle, systemImage: "camera.fill", accentColor: accentColor,
                                      isPrimary: true) { onPick(.camera) }
                }
                ImageSourceButton(libraryTitle, systemImage: "photo.on.rectangle.angled",
                                  accentColor: accentColor) { onPick(.photoLibrary) }
                if let onFiles {
                    ImageSourceButton("Import from Files", systemImage: "folder.fill", accentColor: accentColor,
                                      action: onFiles)
                }
                if let manualTitle, let onManual {
                    ImageSourceButton(manualTitle, systemImage: "square.and.pencil", accentColor: accentColor, action: onManual)
                        .accessibilityIdentifier(manualIdentifier ?? "scanner-manual")
                }
            }
            .padding(.horizontal, 32)

            Spacer()
        }
    }
}

/// One way to get the photo, full width: the primary one (the camera) filled in
/// `accentColor` with white or black text, whichever reads; the rest on the field colour. Shared with
/// `ScannerCaptureControls`.
struct ImageSourceButton: View {
    let title: String
    let systemImage: String
    let accentColor: Color
    let isPrimary: Bool
    let action: () -> Void

    @Environment(\.self) private var environment

    init(_ title: String, systemImage: String, accentColor: Color, isPrimary: Bool = false,
         action: @escaping () -> Void) {
        self.title = title
        self.systemImage = systemImage
        self.accentColor = accentColor
        self.isPrimary = isPrimary
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            Label(title, systemImage: systemImage)
                .appFont(size: 16, weight: .semibold)
                .foregroundStyle(isPrimary ? accentColor.textOnFill(in: environment) : Color.primary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 15)
                .background(isPrimary ? accentColor : Theme.current.field,
                            in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}
#endif
