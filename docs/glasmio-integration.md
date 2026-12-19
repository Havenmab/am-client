# Glasmio integration

MeiloX uses [Glasmio `7dcec5a`](https://github.com/NEORUAA/Glasmio/commit/7dcec5a4e0170f0fd78aa5aa8fc0155b735a5c7d)
for the source build. Check out that revision in `../Glasmio` or set
`glasmio.sourceDir` to a separate copy. The source build applies the MeiloX
menu, settings rows, horizontal toolbar, and inline accessory patches to its generated copy of Glasmio.
Its loading indicators use the steady rotation from pull-to-refresh, exposed by
`GlasmioProgressIndicator` in [Glasmio `58b9221`](https://github.com/NEORUAA/Glasmio/commit/58b92215a9188a281c6b248cc9fadd0b55ccb5e9).
Recording, materials and effects use Glasmio's renderer and public API under
`io.github.neoruaa.glasmio.glass.render`.
Retained third-party code keeps its attribution.

## Navigation and scrolling

`GlasmioNavigationBarWithTrailingItem` owns the navigation/search material and
interaction. Search retains its route and action independently of the main tabs.
Its allocation is 58 dp, with a 44 dp compact material and 50 dp expanded tab
items. The bottom bar uses 16 sp symbol glyphs.

Pushed pages use Glasmio's iOS push, pop and predictive-pop factories with the
current layout direction and display density. Each tab keeps its own page stack.
Global Search keeps a separate stack and returns to the previous tab's current
page when its root closes. Tab switches and sibling library categories fade.
Reselecting the active tab in the bottom or top bar returns to its root.

In the source build, press and hold the shared Back button to see the current
tab's previous pages and jump directly to one of them. Search uses its own
history. A tap still follows the page's normal Back action.

Single-column detail pages keep the bottom tab bar. The temporary playlist locate
button floats above the MiniPlayer without displacing the navigation. Search
screens and pages with a comment or conversation composer use their own bottom
controls. Page content reserves space for the controls it presents.
The bottom bar, MiniPlayer and bottom search share a 20 dp baseline, increased
as needed by the navigation or cutout inset. Search also clears the IME.

In the source build, landscape windows shorter than 600 dp use Glasmio's 44 dp
horizontal bottom bar. The shared and standalone page toolbars use the same
36 dp side margins. With the status bar hidden, the top inset is at least 12 dp,
with larger cutout and caption insets taking precedence. Toolbar menus open
8 dp inward from the corresponding edge of the laid-out button. Taller
landscape windows use `GlasmioTabBar` in the measured shared top-bar slot.
Windows with a short side of at least 600 dp and a short-to-long side ratio
of at least 4:5 use the same top tabs and two-pane player in either orientation.
Resizing the window preserves the selected lyrics or queue page. This lets an
unfolded device switch layouts even when Android keeps reporting portrait.
`GlasmioAdaptiveNavigationScaffold` owns the top-tabs/sidebar transition and
preserves the chosen sidebar state through rotation. The sidebar provides the
app's main destinations, search, and library routes; the local landscape tab-bar
renderer has been removed. Its toolbar aligns with the shared page controls.
The collapsible Library section reuses `LibraryPage` labels, symbols and category
routes from the Apple Music-style library page, including its podcast visibility setting.
The attached sidebar uses Glasmio's planar sidebar material and native toggle icon.
Adjacent page content extends beneath it through a caller-owned content backdrop
shared by the navigation and adaptive scaffolds. The source includes active search
results and the opaque page base, while shared header controls and top tabs remain
outside the mirror. Page backgrounds and foreground insets keep their existing ownership.

Page backgrounds retain the full viewport beneath the sidebar material. Page
content, titles, shared controls, floating search, composers and the collapsed
MiniPlayer consume the sidebar foreground insets. Full-screen player content
keeps its own layout. The shared mini/full player host uses the adaptive overlay
slot, above both columns, so opening it preserves the sidebar and page width
underneath. Page titles return when the sidebar replaces the top tabs.

`MeiloXNavigationScrollState` adapts Glasmio's scroll-away driver to the app's real
list and grid viewports. Each mounted route publishes its viewport through its
existing page header. The root retains one compact history across route changes.
The active page can drive that history while bottom navigation is visible.

The driver requires 96 dp of scroll range and 64 dp of consumed movement. Its
independent hint reaches a five-percent shrink. The navigation target uses damping
0.8 and response 0.3 s; hint tracking, deceleration and reset use 0.1, 0.5 and 0.3 s.
Programmatic scrolling does not start a user scroll-away session. MeiloX also
expands after 64 dp of consumed reverse scrolling inside a page, rather than
requiring the list to cross its top boundary. Small direction changes cancel
against that accumulated distance.
Once a list is at the bottom, a fresh upward pull toggles the bar once.
A page without a scroll range can reveal inherited compact controls.

## MiniPlayer accessory

The local iOS runtime contains Music resources but lacks the Music executable and
MusicApplication binary. The geometry and motion below come from UIKit 27's phone
floating accessory path. MeloX's Swift `tabViewBottomAccessory` caller supplies the
content reference; its values are not presented as recovered Apple Music constants.

In the single-column layout, the regular accessory is 44 dp high and sits 8 dp above the navigation. The
44 dp inline accessory shares the center line of the compact navigation and
auxiliary materials, with 14 dp gaps to their visible edges. MeiloX retains its
existing artwork, text, buttons and content layout; the migration changes the
outer accessory shell and its motion. The Swift MeloX caller remains a reference
for the system accessory API, rather than replacing MeiloX's content styling.

Short landscape windows use the 44 dp portrait MiniPlayer on the same row as
the bottom navigation. The player fills the space between the leading tabs and
trailing Search control, keeping a 14 dp gap to each. It widens as the leading
surface shrinks and follows the same navigation progress on the way back.

The portrait accessory has separate horizontal and vertical presentation channels:

| Transition | Intermediate frame | Intermediate spring | Final spring |
| --- | --- | --- | --- |
| Collapse | Target X/width, current Y/height | 0.72 / 0.36 s | 0.76 / 0.42 s |
| Expand | Current X/width, target Y/height | 0.72 / 0.30 s | 0.72 / 0.36 s |

The final presentation starts after 50 ms, overlapping the intermediate spring.
The final model frame is written synchronously. A model-frame midpoint movement
of at most 15 dp uses one critical 0.3 s spring instead. Compose preserves channel
continuity when retargeting; its integrator is not UIKit's private animator.

The navigation and accessory use Glasmio's `glasmioNavigationScrollHint` modifier
with a shared parent pivot. MeiloX does not apply an additional five-percent scale.
The pivot uses
the regular layout reservation through the bottom of the window, including bottom
insets, even when the visible accessory is inline. MeiloX applies the equivalent
transform to the two visible layers rather than scaling the full-screen player.

During navigation resizing, Glasmio supplies the current material source size and
visual bounds from the same geometry. A retained layout registration therefore
cannot stretch the capsule's circular end caps into elliptical corners.

## Material and player lifetime

The MiniPlayer keeps its own `GlassSurface`. Glasmio's navigation contact owns two
active members; adding the MiniPlayer as a third member would invalidate that
surface. Bottom control surfaces sample the recorded page. The navigation
indicator samples the rendered bar material over its local container.

Artwork, press and content coordinates remain part of the player sheet's opening
capture. While the full player is visible, the hidden MiniPlayer settles to its
return endpoint. Playback restoration still reverses an in-flight dismissal.
Route-specific MiniPlayer appearance remains independent of the root tab theme.

Glass HDR effects are opt-in and default to off. The Activity reads the persisted
HDR, Liquid Glass and Reduce Transparency settings before creating Compose layers.
HDR is requested only with Liquid Glass enabled and Reduce Transparency disabled;
changing that effective policy recreates the Activity's material layers. Unsupported
displays retain SDR output. Control lenses sample their local Card or Sheet
background. Sheet menus use a sheet-owned source, and the toolbar buttons retain
their regular navigation material. Sheet content rebound settles independently
of sheet dragging.

Settings use framed `GlasmioGroupedList` sections and 20 dp horizontal row insets.
Compact navigation, choice, and switch rows are 52 dp. Settings symbols use Glasmio's
default 24 dp size and regular weight, with a 16 dp gap before the label. Switch input belongs
to the switch itself. Preference rows grow to fit wrapped titles and descriptions. Sliders use
the list row's adjustment slot with 20 dp horizontal insets and 12 dp of padding below the control.
Group footers sit 8 dp below the frame and align with plain row text. Tab-order dividers start at the
label and end 20 dp from the group edge.
The Apple Music library category overview, including Followed Artists, uses unframed
`GlasmioListRow` with its built-in disclosure and zero outer horizontal padding. Alerts retain
their payload while `visible` becomes false, and sheets use the shared dismissal
controller so success and cancellation preserve the native exit animation.

Local native decompilation, parameters and caller references are retained in
[the ignored research folder](../.local-research/ios/applemusic-mini-player/FINDINGS.md).

## Private messages

Private-message rows use `GlasmioMessageBubble` and `GlasmioMessageContextMenu`.
The application owns sender/time labels, width limits, resource-card navigation,
and the copy callback. Glasmio owns the balloon outline, retained preview, safe-area
placement, and dismissal motion. Reactions remain disabled for the NetEase service.

The bundled SF Pro 22 font covers Glasmio's complete SF Symbols catalog, including
the message action symbols. The shared icon resolver handles missing host glyphs.
