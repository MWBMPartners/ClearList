import AVFoundation
import Foundation
import SwiftUI
import Testing
@testable import Clearlist

/// Half-folded layouts (iPhone Duo): which posture a view is in, keeping content
/// off the fold and the camera, which camera a scanner uses, and what the
/// half-folded screens show. Geometry is in points, as the iPhone Duo simulator
/// reports it.
struct FoldLayoutTests {
    // Inner display held like a laptop (landscape-left): the crease runs across.
    let laptop = CGSize(width: 669, height: 951)
    let laptopFold = CGRect(x: 0, y: 455, width: 669, height: 40)
    // Held like a book: the crease runs down.
    let book = CGSize(width: 951, height: 669)
    let bookFold = CGRect(x: 455, y: 0, width: 40, height: 669)

    // MARK: Posture

    @Test func noFoldIsFlat() {
        #expect(FoldLayout.posture(folds: [], in: laptop) == .flat)
        #expect(!FoldPosture.flat.isFolded)
    }

    @Test func aFoldAcrossIsLaptopAndDownIsBook() {
        #expect(FoldLayout.posture(folds: [laptopFold], in: laptop) == .laptop)
        #expect(FoldLayout.posture(folds: [bookFold], in: book) == .book)
        #expect(FoldPosture.laptop.isFolded && FoldPosture.book.isFolded)
    }

    @Test func aFoldBesideTheViewIsFlat() {
        // The bottom pane of a laptop arrangement: the fold is just above it.
        let pane = CGSize(width: 669, height: 455)
        #expect(FoldLayout.posture(folds: [CGRect(x: 0, y: -40, width: 669, height: 40)], in: pane) == .flat)
    }

    @Test func aFoldAtTheEdgeOnlyIsFlat() {
        // A sheet on the leading page of a book fold, its edge into the hinge.
        let sheet = CGSize(width: 458, height: 640)
        let fold = CGRect(x: 447, y: 0, width: 40, height: 640)
        #expect(FoldLayout.posture(folds: [fold], in: sheet) == .flat)
    }

    // MARK: Keeping off the fold

    @Test func contentKeepsItsSideOfAFoldAcross() {
        let after = FoldLayout.insets(clearingFolds: [laptopFold], in: laptop, keep: .after)
        #expect(after == EdgeInsets(top: 495, leading: 0, bottom: 0, trailing: 0))
        let before = FoldLayout.insets(clearingFolds: [laptopFold], in: laptop, keep: .before)
        #expect(before == EdgeInsets(top: 0, leading: 0, bottom: 496, trailing: 0))
    }

    @Test func contentKeepsItsPageOfAFoldDown() {
        let after = FoldLayout.insets(clearingFolds: [bookFold], in: book, keep: .after)
        #expect(after == EdgeInsets(top: 0, leading: 495, bottom: 0, trailing: 0))
        let before = FoldLayout.insets(clearingFolds: [bookFold], in: book, keep: .before)
        #expect(before == EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 496))
    }

    @Test func withoutASideContentTakesTheRoomierOne() {
        let fold = CGRect(x: 0, y: 300, width: 669, height: 40)
        let insets = FoldLayout.insets(clearingFolds: [fold], in: laptop)
        #expect(insets == EdgeInsets(top: 340, leading: 0, bottom: 0, trailing: 0))
    }

    @Test func aFoldAtTheEdgeTrimsThatEdgeWhateverTheSide() {
        let sheet = CGSize(width: 458, height: 640)
        let fold = CGRect(x: 447, y: 0, width: 40, height: 640)
        let insets = FoldLayout.insets(clearingFolds: [fold], in: sheet, keep: .after)
        #expect(insets == EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 11))
    }

    @Test func aFoldBesideTheViewChangesNothing() {
        let pane = CGSize(width: 669, height: 455)
        let insets = FoldLayout.insets(clearingFolds: [CGRect(x: 0, y: 455, width: 669, height: 40)], in: pane)
        #expect(insets == EdgeInsets())
    }

    // MARK: Keeping off the camera

    @Test func textClearsTheOuterCameraFromTheCheapestEdge() {
        // The outer display's camera, top right of a 466 × 678 view.
        let camera = CGRect(x: 399, y: 29, width: 37, height: 37)
        let insets = FoldLayout.insets(clearingOcclusions: [camera], in: CGSize(width: 466, height: 678))
        #expect(insets == EdgeInsets(top: 66, leading: 0, bottom: 0, trailing: 0))
    }

    @Test func aCameraOutsideTheViewChangesNothing() {
        // Content inside the safe area: the camera sits in the inset beside it.
        let camera = CGRect(x: 399, y: 29, width: 37, height: 37)
        let insets = FoldLayout.insets(clearingOcclusions: [camera], in: CGSize(width: 382, height: 640))
        #expect(insets == EdgeInsets())
    }

    @Test func eachOcclusionIsClearedOnItsOwnEdge() {
        let size = CGSize(width: 400, height: 800)
        let top = CGRect(x: 180, y: 0, width: 40, height: 30)
        let side = CGRect(x: 380, y: 400, width: 20, height: 60)
        let insets = FoldLayout.insets(clearingOcclusions: [top, side], in: size)
        #expect(insets == EdgeInsets(top: 30, leading: 0, bottom: 0, trailing: 20))
    }

    // MARK: Camera direction

    let wide = CameraCandidate(uniqueID: "back-wide", deviceType: .builtInWideAngleCamera)
    let triple = CameraCandidate(uniqueID: "back-triple", deviceType: .builtInTripleCamera)
    let ultraWide = CameraCandidate(uniqueID: "back-ultra", deviceType: .builtInUltraWideCamera)
    /// A kind of camera the preference doesn't list (iPhone Duo's display cameras, say).
    let displayCamera = CameraCandidate(
        uniqueID: "outer-display",
        deviceType: AVCaptureDevice.DeviceType(rawValue: "AVCaptureDeviceTypeBuiltInOuterUltraWideCamera"))

    @Test func withoutDirectionsTheDefaultCameraIsUsedAsBefore() {
        #expect(CameraDirection.choice(facingAway: nil, current: nil) == .systemDefault)
        #expect(CameraDirection.choice(facingAway: nil, current: "back-wide") == .keepCurrent)
    }

    @Test func aCameraStillFacingAwayIsKept() {
        // Even when a better one also faces away: no switching mid-scan for nothing.
        #expect(CameraDirection.choice(facingAway: [triple, wide], current: "back-wide") == .keepCurrent)
    }

    @Test func aCameraNowFacingThePersonIsSwitchedForTheBestFacingAway() {
        // Opening the phone moved the scanner to the other display.
        let choice = CameraDirection.choice(facingAway: [ultraWide, displayCamera, triple], current: "front")
        #expect(choice == .switchTo("back-triple"))
    }

    @Test func theFirstAnswerSwitchesFromTheDefaultWhenItFacesThePerson() {
        #expect(CameraDirection.choice(facingAway: [wide], current: "inner-display") == .switchTo("back-wide"))
    }

    @Test func anUnlistedKindOfCameraStillScansWhenItsTheOnlyOne() {
        #expect(CameraDirection.choice(facingAway: [displayCamera], current: "front") == .switchTo("outer-display"))
    }

    @Test func noCameraFacingAwayStopsRatherThanScanAFace() {
        #expect(CameraDirection.choice(facingAway: [], current: "front") == .noneFacingAway)
        #expect(CameraDirection.choice(facingAway: [], current: nil) == .noneFacingAway)
    }

    @Test func equallyGoodCamerasKeepTheMapsOrder() {
        let other = CameraCandidate(uniqueID: "back-wide-2", deviceType: .builtInWideAngleCamera)
        #expect(CameraDirection.best(of: [other, wide], preference: CameraDirection.scanningPreference) == other)
        #expect(CameraDirection.best(of: [], preference: CameraDirection.scanningPreference) == nil)
    }

    // MARK: Barcode scanner

    @Test func closedOrOpenAProductIsAddedAndTheScannerCloses() {
        #expect(BarcodeScanFlow.afterLookup(isFolded: false, waiting: 0) == .addAndClose)
    }

    @Test func halfFoldedProductsWaitToBeAddedTogether() {
        #expect(BarcodeScanFlow.afterLookup(isFolded: true, waiting: 0) == .keepForAdding)
        #expect(BarcodeScanFlow.afterLookup(isFolded: true, waiting: 3) == .keepForAdding)
    }

    @Test func productsAlreadyWaitingKeepTheNextOneWithThemAfterOpening() {
        #expect(BarcodeScanFlow.afterLookup(isFolded: false, waiting: 2) == .keepForAdding)
    }

    // MARK: Shopping Mode's focus

    @Test func theFocusIsTheFirstItemStillToGetInRouteOrder() {
        let flashing = ListItem(name: "Bananas", category: .produce, isChecked: true)
        let spinach = ListItem(name: "Spinach", category: .produce)
        let milk = ListItem(name: "Milk", category: .dairy)
        let focus = ShoppingItemOrdering.focus(in: [(category: .produce, items: [flashing, spinach]), (category: .dairy, items: [milk])])
        #expect(focus?.current.id == spinach.id)
        #expect(focus?.aisle == .produce)
        #expect(focus?.next?.id == milk.id)
    }

    @Test func theFocusMovesOnToTheNextAisle() {
        let flashing = ListItem(name: "Spinach", category: .produce, isChecked: true)
        let milk = ListItem(name: "Milk", category: .dairy)
        let focus = ShoppingItemOrdering.focus(in: [(category: .produce, items: [flashing]), (category: .dairy, items: [milk])])
        #expect(focus?.current.id == milk.id)
        #expect(focus?.aisle == .dairy)
        #expect(focus?.next == nil)
    }

    @Test func nothingLeftToGetHasNoFocus() {
        let flashing = ListItem(name: "Milk", category: .dairy, isChecked: true)
        #expect(ShoppingItemOrdering.focus(in: [(category: .dairy, items: [flashing])]) == nil)
        #expect(ShoppingItemOrdering.focus(in: [(category: AisleCategory, items: [ListItem])]()) == nil)
    }
}
