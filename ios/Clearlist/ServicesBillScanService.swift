//
//  ServicesBillScanService.swift
//  Clearlist
//
//  Reading a restaurant bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.3): signed in, the
//  photo goes to parse-receipt in bill mode, which spends one of the month's AI scans (shared with
//  receipts; the server gives it back on any failure); then, or signed out, on-device OCR reads it.
//  Never the personal Anthropic key (decision D12). The result is a `BillDraft` for the editor.
//

import Foundation

/// The bill reader isn't on this server yet: it answered a bill scan with a grocery receipt.
enum BillScanError: LocalizedError, Equatable {
    case unavailable

    var errorDescription: String? {
        switch self {
        case .unavailable: return "Bill reading isn't available yet."
        }
    }
}

/// What a scan produced: the draft for the editor, and why the AI didn't read it (shown above the review), if it didn't.
struct BillScanOutcome {
    var draft: BillDraft
    var aiFallbackMessage: String?
}

enum BillScanService {
    /// The server's bill as a draft (bounded): its currency when it's valid, else `hint`, else GBP
    /// (`currencyFromReceipt` false then); quantities 1…999; amounts 0…10⁹; names and the merchant cut;
    /// a real date or none; at most 300 lines. A line without a name is dropped.
    static func draft(from bill: SupabaseBill, hint: String?) -> BillDraft {
        let printed = BillDraft.validCurrency(bill.currency)
        var draft = BillDraft(currency: printed ?? BillDraft.validCurrency(hint) ?? "GBP", source: .scan)
        draft.currencyFromReceipt = printed != nil && bill.currencyFromReceipt == true
        draft.merchant = bill.merchant
        draft.billDate = bill.date
        draft.lines = bill.lines.map {
            BillDraft.Line(name: $0.name, quantity: $0.quantity ?? 1, unitPriceMinor: $0.unitPriceMinor.flatMap { $0 >= 0 ? $0 : nil },
                           totalMinor: $0.totalMinor)
        }
        draft.service = BillMath.Extra(amountMinor: bill.serviceMinor ?? 0, split: .proRata)
        draft.tip = BillMath.Extra(amountMinor: bill.tipMinor ?? 0, split: .proRata)
        draft.tax = BillMath.Extra(amountMinor: bill.taxMinor ?? 0, split: .proRata)
        draft.discount = BillMath.Extra(amountMinor: bill.discountMinor.map(abs) ?? 0, split: .proRata)
        draft.taxIncludedMinor = bill.taxIncludedMinor
        draft.receiptTotalMinor = bill.totalMinor
        return draft.bounded()
    }

    /// The line shown when the AI path failed and OCR read the bill instead.
    @MainActor static func fallbackMessage(for error: Error) -> String {
        switch error {
        case let limit as ScanLimitError: return limit.errorDescription ?? limit.message
        // A refusal of the bill reader (too large, no lines, declined) is already written for people.
        case SupabaseError.httpError(_, let message)
            where message != SupabaseError.accountUnavailable && !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty:
            return message
        // The app's own errors in their words; a dropped connection or a reply that couldn't be read in one plain sentence.
        default: return ErrorText.message(for: error)
        }
    }

    /// The scan with its two readers: `ai` when signed in, and when it fails (or signed out) `ocr`.
    /// A failure becomes `aiFallbackMessage`; signed out there's none.
    @MainActor static func outcome(signedIn: Bool, ai: () async throws -> BillDraft,
                                   ocr: () async -> BillDraft) async -> BillScanOutcome {
        guard signedIn else { return BillScanOutcome(draft: await ocr(), aiFallbackMessage: nil) }
        do {
            return BillScanOutcome(draft: try await ai(), aiFallbackMessage: nil)
        } catch {
            return BillScanOutcome(draft: await ocr(), aiFallbackMessage: fallbackMessage(for: error))
        }
    }

    /// An amount the OCR read as minor units of `code`: rounded half up at the ISO 4217 exponent; nil when
    /// it isn't a finite number.
    nonisolated static func ocrMinor(_ value: Double, code: String) -> Int64? {
        guard value.isFinite, abs(value) <= Double(ServerBounds.billMaxMinor) else { return nil }
        let exponent = Int16(MinorUnits.exponent(code))
        let rounding = NSDecimalNumberHandler(roundingMode: .plain, scale: exponent, raiseOnExactness: false,
                                              raiseOnOverflow: false, raiseOnUnderflow: false, raiseOnDivideByZero: false)
        let scaled = NSDecimalNumber(value: value).rounding(accordingToBehavior: rounding).multiplying(byPowerOf10: exponent)
        return scaled.int64Value
    }
}

#if canImport(UIKit)
import UIKit

extension BillScanService {
    /// Reads `image` as a bill (M7 §5.3): signed in, through parse-receipt's bill mode (recording the
    /// allowance it reports), then on-device OCR when that fails; signed out, OCR only.
    /// `onDeviceOnly` skips the AI (the person chose "Use On-Device" in the AI notice).
    @MainActor static func scan(image: UIImage, onDeviceOnly: Bool = false) async -> BillScanOutcome {
        let manager = SupabaseManager.shared
        let currency = CurrencyFormat.currencyCode
        return await outcome(signedIn: manager.isAuthenticated && !onDeviceOnly, ai: {
            let lease = manager.accountLease
            // Painted over on the phone first (GDPR sweep DV-02); a photo that can't be painted isn't sent.
            let response: SupabaseBillResponse
            do {
                response = try await PhotoRedaction.scan(image: image) { upload in
                    try await manager.parseBill(imageBase64: upload.jpeg.base64EncodedString(), currencyHint: currency,
                                                redaction: upload)
                }
            } catch let limit as ScanLimitError {
                ScanAllowance.shared.record(limit.balance, lease: lease)
                throw limit
            }
            if let balance = response.balance {
                ScanAllowance.shared.record(balance, lease: lease)
            } else {
                Task { await ScanAllowance.shared.refresh() }
            }
            guard let bill = response.bill else { throw BillScanError.unavailable }
            return draft(from: bill, hint: currency)
        }, ocr: {
            let lines = await ReceiptScannerService.recogniseText(in: image)
            return draft(fromOCR: ReceiptScannerService.parse(lines: lines), currency: currency)
        })
    }

    /// On-device OCR's receipt as a draft: each item a line (quantity 1…999, its total in minor units,
    /// a negative one taken off as discount), the store's name as the merchant unless it's unknown, and
    /// the printed total. The currency is the device's, so `currencyFromReceipt` is false.
    static func draft(fromOCR receipt: ParsedReceipt, currency: String) -> BillDraft {
        var draft = BillDraft(currency: BillDraft.validCurrency(currency) ?? "GBP", source: .scan)
        draft.currencyFromReceipt = false
        var discount: Int64 = 0
        for item in receipt.items {
            guard let total = ocrMinor(item.totalPrice, code: draft.currency) else { continue }
            if total < 0 { discount += -total; continue }
            let quantity = Int64(ReceiptQuantity.clamped(item.quantity))
            let unit = ocrMinor(item.unitPrice, code: draft.currency).flatMap { $0 >= 0 && quantity > 1 ? $0 : nil }
            draft.lines.append(BillDraft.Line(name: item.name, quantity: quantity, unitPriceMinor: unit, totalMinor: total))
        }
        draft.discount = BillMath.Extra(amountMinor: discount, split: .proRata)
        draft.merchant = receipt.storeName == "Unknown Store" ? nil : receipt.storeName
        draft.receiptTotalMinor = receipt.total.flatMap { ocrMinor($0, code: draft.currency) }.flatMap { $0 >= 0 ? $0 : nil }
        return draft.bounded()
    }
}
#endif
