#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIST_DIR="$ROOT_DIR/dist"
APP_DIR="$DIST_DIR/DASH.app"
CONTENTS_DIR="$APP_DIR/Contents"
MACOS_DIR="$CONTENTS_DIR/MacOS"
RESOURCES_DIR="$CONTENTS_DIR/Resources"

echo "Building DASH for macOS (release)..."
cd "$ROOT_DIR"
swift build -c release

BIN_PATH="$(swift build -c release --show-bin-path)/DASH"
if [[ ! -f "$BIN_PATH" ]]; then
  echo "Error: compiled binary not found at $BIN_PATH" >&2
  exit 1
fi

rm -rf "$APP_DIR"
mkdir -p "$MACOS_DIR" "$RESOURCES_DIR"
cp "$BIN_PATH" "$MACOS_DIR/DASH"
chmod +x "$MACOS_DIR/DASH"

# Generate DASH macOS .icns icon matching the 4-bar prism logo
ICONSET_DIR="$DIST_DIR/AppIcon.iconset"
rm -rf "$ICONSET_DIR"
mkdir -p "$ICONSET_DIR"

swift - "$ICONSET_DIR" <<'SWIFT'
import AppKit
import Foundation

let iconsetPath = CommandLine.arguments[1]
let sizes: [(name: String, px: Int)] = [
    ("icon_16x16.png", 16),
    ("icon_16x16@2x.png", 32),
    ("icon_32x32.png", 32),
    ("icon_32x32@2x.png", 64),
    ("icon_128x128.png", 128),
    ("icon_128x128@2x.png", 256),
    ("icon_256x256.png", 256),
    ("icon_256x256@2x.png", 512),
    ("icon_512x512.png", 512),
    ("icon_512x512@2x.png", 1024)
]

func renderIcon(px: Int) -> Data {
    let size = CGFloat(px)
    let rep = NSBitmapImageRep(
        bitmapDataPlanes: nil,
        pixelsWide: px,
        pixelsHigh: px,
        bitsPerSample: 8,
        samplesPerPixel: 4,
        hasAlpha: true,
        isPlanar: false,
        colorSpaceName: .deviceRGB,
        bytesPerRow: 0,
        bitsPerPixel: 0
    )!
    NSGraphicsContext.saveGraphicsState()
    let ctx = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.current = ctx
    let cg = ctx.cgContext

    // Standard macOS rounded app icon inset & superellipse radius
    let inset = size * 0.085
    let rect = CGRect(x: inset, y: inset, width: size - inset * 2, height: size - inset * 2)
    let radius = rect.width * 0.225
    let bgPath = CGPath(roundedRect: rect, cornerWidth: radius, cornerHeight: radius, transform: nil)
    cg.addPath(bgPath)
    cg.clip()

    // Radial gradient matching app_icon_background.xml
    let colors = [
        CGColor(red: 0.102, green: 0.118, blue: 0.149, alpha: 1.0),
        CGColor(red: 0.035, green: 0.043, blue: 0.055, alpha: 1.0),
        CGColor(red: 0.0, green: 0.0, blue: 0.0, alpha: 1.0)
    ] as CFArray
    let locations: [CGFloat] = [0.0, 0.58, 1.0]
    let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: locations)!
    let center = CGPoint(x: size * 0.5, y: size * 0.62)
    cg.drawRadialGradient(gradient, startCenter: center, startRadius: 0, endCenter: center, endRadius: rect.width * 0.72, options: [.drawsAfterEndLocation])

    // Subtle rim highlight
    cg.addPath(bgPath)
    cg.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.12))
    cg.setLineWidth(max(1.0, size * 0.008))
    cg.strokePath()

    // 4-bar DASH prism mark centered inside squircle
    let markW = rect.width * 0.64
    let markH = markW * (56.0 / 64.0)
    let ox = (size - markW) / 2.0
    let oy = (size - markH) / 2.0
    let sx = markW / 64.0
    let sy = markH / 56.0

    func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
        // Flip y because CoreGraphics origin is bottom-left
        CGPoint(x: ox + x * sx, y: oy + (56.0 - y) * sy)
    }

    let bars: [(CGFloat, CGFloat, CGFloat, CGFloat, CGColor)] = [
        (3, 17, 25, 11, CGColor(red: 0.961, green: 0.835, blue: 0.361, alpha: 1)),
        (15, 29, 37, 23, CGColor(red: 0.353, green: 0.843, blue: 0.910, alpha: 1)),
        (27, 41, 49, 35, CGColor(red: 0.494, green: 0.851, blue: 0.467, alpha: 1)),
        (39, 53, 61, 47, CGColor(red: 0.918, green: 0.447, blue: 0.753, alpha: 1))
    ]
    for bar in bars {
        let p = CGMutablePath()
        p.move(to: pt(bar.0, 45))
        p.addLine(to: pt(bar.1, 11))
        p.addLine(to: pt(bar.2, 11))
        p.addLine(to: pt(bar.3, 45))
        p.closeSubpath()
        cg.addPath(p)
        cg.setFillColor(bar.4)
        cg.fillPath()
    }

    NSGraphicsContext.restoreGraphicsState()
    return rep.representation(using: .png, properties: [:])!
}

for item in sizes {
    let data = renderIcon(px: item.px)
    let outURL = URL(fileURLWithPath: iconsetPath).appendingPathComponent(item.name)
    try data.write(to: outURL)
}
SWIFT

iconutil -c icns "$ICONSET_DIR" -o "$RESOURCES_DIR/AppIcon.icns"
rm -rf "$ICONSET_DIR"

cat > "$CONTENTS_DIR/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleDisplayName</key>
    <string>DASH</string>
    <key>CFBundleExecutable</key>
    <string>DASH</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
    <key>CFBundleIdentifier</key>
    <string>tv.afterglow.macos</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>DASH</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>3.0.1</string>
    <key>CFBundleVersion</key>
    <string>301</string>
    <key>LSApplicationCategoryType</key>
    <string>public.app-category.entertainment</string>
    <key>LSMinimumSystemVersion</key>
    <string>14.0</string>
    <key>NSAppTransportSecurity</key>
    <dict>
        <key>NSAllowsArbitraryLoads</key>
        <true/>
    </dict>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSPrincipalClass</key>
    <string>NSApplication</string>
</dict>
</plist>
PLIST

codesign --force --deep --sign - "$APP_DIR"
echo "Built macOS app bundle at: $APP_DIR"
