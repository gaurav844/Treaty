import SwiftUI
import UIKit

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        if let ids = launchOptions?[.bluetoothCentrals] as? [String] {
            SpikeCentral.shared.note("relaunched by iOS for Bluetooth restoration: \(ids)")
        }
        // Create the central at launch so CoreBluetooth state restoration can deliver willRestoreState.
        SpikeCentral.shared.start()
        return true
    }
}

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup {
            // Phase 0 spike screen; kept as a re-pair fallback until the real iOS app arrives in M6 (iosKit).
            SpikeView()
        }
    }
}
