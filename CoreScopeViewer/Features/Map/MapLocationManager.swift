@preconcurrency import CoreLocation

@MainActor
final class MapLocationManager: NSObject, @preconcurrency CLLocationManagerDelegate {
    private let locationManager = CLLocationManager()
    private var completion: ((CLLocation) -> Void)?
    private var failure: (() -> Void)?
    private var timeoutTask: Task<Void, Never>?

    var authorizationStatus: CLAuthorizationStatus { locationManager.authorizationStatus }

    var isAuthorized: Bool {
        switch authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: true
        default: false
        }
    }

    override init() {
        super.init()
        locationManager.delegate = self
        locationManager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    func requestCurrentLocation(
        allowsAuthorizationPrompt: Bool = true,
        completion: @escaping (CLLocationCoordinate2D) -> Void,
        failure: @escaping () -> Void
    ) {
        requestLocationFix(allowsAuthorizationPrompt: allowsAuthorizationPrompt, completion: {
            completion($0.coordinate)
        }, failure: failure)
    }

    func requestLocationFix(
        allowsAuthorizationPrompt: Bool = true,
        completion: @escaping (CLLocation) -> Void,
        failure: @escaping () -> Void
    ) {
        self.completion = completion
        self.failure = failure

        switch locationManager.authorizationStatus {
        case .notDetermined:
            if allowsAuthorizationPrompt {
                locationManager.requestWhenInUseAuthorization()
            } else {
                finishWithFailure()
            }
        case .authorizedAlways, .authorizedWhenInUse:
            if let cachedLocation = locationManager.location, isUsable(cachedLocation) {
                finish(with: cachedLocation)
            } else {
                startLocationUpdate()
            }
        case .denied, .restricted:
            finishWithFailure()
        @unknown default:
            finishWithFailure()
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard completion != nil else { return }

        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse:
            startLocationUpdate()
        case .denied, .restricted:
            finishWithFailure()
        case .notDetermined:
            break
        @unknown default:
            finishWithFailure()
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard completion != nil, let location = locations.last(where: isUsable) else { return }
        finish(with: location)
    }

    /// Cancel when a caller leaves its editor, without delivering a late result into a draft.
    func cancelRequest() {
        timeoutTask?.cancel()
        timeoutTask = nil
        locationManager.stopUpdatingLocation()
        completion = nil
        failure = nil
    }

    private func isUsable(_ location: CLLocation) -> Bool {
        let age = Date().timeIntervalSince(location.timestamp)
        return (0...120).contains(age) && location.horizontalAccuracy >= 0
            && CLLocationCoordinate2DIsValid(location.coordinate)
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        finishWithFailure()
    }

    private func startLocationUpdate() {
        locationManager.startUpdatingLocation()
        timeoutTask?.cancel()
        timeoutTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard !Task.isCancelled else { return }
            self?.finishWithFailure()
        }
    }

    private func finish(with location: CLLocation) {
        timeoutTask?.cancel()
        timeoutTask = nil
        locationManager.stopUpdatingLocation()
        let callback = completion
        completion = nil
        failure = nil
        callback?(location)
    }

    private func finishWithFailure() {
        timeoutTask?.cancel()
        timeoutTask = nil
        locationManager.stopUpdatingLocation()
        let callback = failure
        completion = nil
        failure = nil
        callback?()
    }
}
