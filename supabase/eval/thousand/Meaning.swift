//
//  Meaning.swift
//
//  Arm B of the menu test (MENU.md): what Apple's own language models on this Mac make of a phrase. One JSON string a line in, one
//  line out: {"w": …, "s": …, "c": …}, each a base64 list of Float32 or null. `w`: the mean of its English word vectors
//  (NLEmbedding.wordEmbedding); `s`: NLEmbedding.sentenceEmbedding, English; `c`: the mean of NLContextualEmbedding's token vectors, for
//  any Latin-script language. Nothing is downloaded: a model whose assets aren't here gives null. `--state` says which are.
//

import Foundation
import NaturalLanguage

@main
struct Meaning {
    static func packed(_ vector: [Double]?) -> Any {
        guard let vector else { return NSNull() }
        return vector.map { Float($0) }.withUnsafeBytes { Data($0) }.base64EncodedString()
    }
    static func mean(_ vectors: [[Double]]) -> [Double]? {
        guard let first = vectors.first else { return nil }
        return first.indices.map { i in vectors.reduce(0) { $0 + $1[i] } / Double(vectors.count) }
    }

    static func main() throws {
        let word = NLEmbedding.wordEmbedding(for: .english), sentence = NLEmbedding.sentenceEmbedding(for: .english)
        var context = NLContextualEmbedding(script: .latin)
        if context?.hasAvailableAssets != true { context = nil }
        try context?.load()
        if CommandLine.arguments.contains("--state") {
            print("word \(word?.vocabularySize ?? 0) words, sentence \(sentence?.dimension ?? 0), contextual \(context?.dimension ?? 0) (\(context?.modelIdentifier ?? "none"))")
            return
        }
        while let line = readLine() {
            let text = try JSONDecoder().decode(String.self, from: Data(line.utf8))
            let words = text.lowercased().split { !$0.isLetter && !$0.isNumber }.compactMap { word?.vector(for: String($0)) }
            var tokens: [[Double]] = []
            try context?.embeddingResult(for: text, language: nil).enumerateTokenVectors(in: text.startIndex..<text.endIndex) { vector, _ in tokens.append(vector); return true }
            let out: [String: Any] = ["w": packed(mean(words)), "s": packed(sentence?.vector(for: text)), "c": packed(mean(tokens))]
            print(String(decoding: try JSONSerialization.data(withJSONObject: out, options: [.sortedKeys]), as: UTF8.self))
        }
    }
}
