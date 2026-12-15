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
    /// Where a trip under way is going: drawn with its road from the car.
    var destination: CLLocationCoordinate2D? = nil
    /// Find car is open on the map: the street around the car, nothing else drawn.
    var finding = false
    let onOpen: () -> Void

    @State private var route: MKPolyline?

    /// Roads are longer than a straight line: the ring stops short of the full range.
    private static let straightLineShare = 0.7

    var body: some View {
        Button(action: onOpen) {
            ZStack(alignment: .bottomTrailing) {
                if let location {
                    Map(initialPosition: .region(region(around: location))) {
                        if let radius, !finding {
                            MapCircle(center: location.coordinate, radius: radius)
                                .foregroundStyle(V.positive.opacity(0.08))
                                .stroke(V.positive.opacity(0.55), style: StrokeStyle(lineWidth: 1.5, dash: [4, 4]))
                        }
                        if let route, !finding {
                            MapPolyline(route).stroke(V.cool, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
                        }
                        if let destination, !finding {
                            Annotation("", coordinate: destination) {
                                Circle().fill(V.cool).frame(width: 34, height: 34)
                                    .overlay(PhIcon(name: "map-pin", size: 18).foregroundStyle(V.ground))
                            }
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
                    .id("\(location.latitude),\(location.longitude),\(rangeKm ?? 0),\(destination?.latitude ?? 0),\(route == nil),\(finding)")
                } else {
                    V.surface
                    Text(locationError ?? String(localized: "Loading the last known position…"))
                        .font(V.body).foregroundStyle(V.textMuted).multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity, maxHeight: .infinity).padding(V.gutter)
                }
                if let label = rangeLabel, !finding {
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
        .disabled(finding)
        .accessibilityLabel("Find car")
        .task(id: "\(location?.latitude ?? 0),\(location?.longitude ?? 0),\(destination?.latitude ?? 0),\(destination?.longitude ?? 0)") {
            route = nil
            guard let car = location?.coordinate, let destination else { return }
            let request = MKDirections.Request()
            request.source = MKMapItem(placemark: MKPlacemark(coordinate: car))
            request.destination = MKMapItem(placemark: MKPlacemark(coordinate: destination))
            request.transportType = .automobile
            route = try? await MKDirections(request: request).calculate().routes.first?.polyline
        }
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
        if finding { return location.region }
        if let destination {
            // The car, the destination and the road between them, with room for the pins.
            var rect = MKMapRect(origin: MKMapPoint(location.coordinate), size: MKMapSize(width: 0, height: 0))
                .union(MKMapRect(origin: MKMapPoint(destination), size: MKMapSize(width: 0, height: 0)))
            if let route { rect = rect.union(route.boundingMapRect) }
            return MKCoordinateRegion(rect.insetBy(dx: -rect.width * 0.2 - 2000, dy: -rect.height * 0.2 - 2000))
        }
        guard let radius else { return location.region }
        return MKCoordinateRegion(center: location.coordinate, latitudinalMeters: radius * 2.3, longitudinalMeters: radius * 2.3)
    }
}
