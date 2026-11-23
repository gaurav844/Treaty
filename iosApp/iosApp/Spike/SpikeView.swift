import SwiftUI

struct SpikeView: View {
    @ObservedObject var central = SpikeCentral.shared

    var body: some View {
        NavigationStack {
            List {
                Section("Status") {
                    Text(central.status).font(.headline)
                }
                Section("Debug") {
                    Button("Forget watch & rescan") { central.forgetAndRescan() }
                    Button("Simulate system kill (tests restoration)", role: .destructive) {
                        central.simulateSystemKill()
                    }
                }
                Section("Log (newest first)") {
                    ForEach(Array(central.lines.enumerated()), id: \.offset) { _, line in
                        Text(line).font(.system(.caption, design: .monospaced))
                    }
                }
            }
            .navigationTitle("Tether spike")
        }
    }
}
