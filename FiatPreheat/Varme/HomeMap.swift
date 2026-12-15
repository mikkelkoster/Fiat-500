import MapKit
import SwiftUI

/// On a wide screen (an iPhone Duo opened up), the half beside the home page: where the car is,
/// with a ring for roughly how far its battery reaches. Tapping it opens Find car.
struct HomeMap: View {
    let location: CarLocation?
    /// Range in km, as the car reports it.
    let rangeKm: Double?
    let useMiles: Bool
    var locationError: String? = nil
    let onOpen: () -> Void

    /// Roads are longer than a straight line: the ring stops short of the full range.
    private static let straightLineShare = 0.7

    var body: some View {
        Button(action: onOpen) {
            ZStack(alignment: .bottomTrailing) {
                if let location {
                    Map(initialPosition: .region(region(around: location))) {
                        if let radius {
                            MapCircle(center: location.coordinate, radius: radius)
                                .foregroundStyle(V.positive.opacity(0.08))
                                .stroke(V.positive.opacity(0.55), style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
                        }
                        Annotation("", coordinate: location.coordinate) {
                            Circle().fill(V.text).frame(width: 40, height: 40)
                                .overlay(PhIcon(name: "car", size: 20).foregroundStyle(V.ground))
                        }
                    }
                    .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
                    .mapControls { }
                    .colorScheme(.dark)
                    // The whole panel is one button; the map itself doesn't pan here.
                    .allowsHitTesting(false)
                    .id("\(location.latitude),\(location.longitude),\(rangeKm ?? 0)")
                } else {
                    V.surface
                    Text(locationError ?? String(localized: "Loading the last known position…"))
                        .font(V.body).foregroundStyle(V.textMuted).multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity, maxHeight: .infinity).padding(V.gutter)
                }
                if let label = rangeLabel {
                    Text(label)
                        .font(V.label).foregroundStyle(V.text)
                        .padding(.horizontal, 12).frame(height: 30)
                        .background(Capsule().fill(V.scrim))
                        .padding(14)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: V.radiusCard, style: .continuous).strokeBorder(V.raised, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Find car")
    }

    private var radius: CLLocationDistance? {
        guard let km = rangeKm, km > 0 else { return nil }
        return km * 1000 * Self.straightLineShare
    }

    private var rangeLabel: String? {
        guard let km = rangeKm, km > 0 else { return nil }
        let value = Int((useMiles ? km / 1.609 : km).rounded())
        return useMiles ? String(localized: "Reach: \(value) mi") : String(localized: "Reach: \(value) km")
    }

    /// The ring with a little room around it, or the street around the car when there's no range.
    private func region(around location: CarLocation) -> MKCoordinateRegion {
        guard let radius else { return location.region }
        return MKCoordinateRegion(center: location.coordinate, latitudinalMeters: radius * 2.3, longitudinalMeters: radius * 2.3)
    }
}
