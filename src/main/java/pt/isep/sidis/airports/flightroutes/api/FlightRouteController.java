package pt.isep.sidis.airports.flightroutes.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import pt.isep.sidis.airports.cqrs.commands.CreateFlightRouteCommand;
import pt.isep.sidis.airports.cqrs.commands.DeactivateFlightRouteCommand;
import pt.isep.sidis.airports.cqrs.commands.FlightRouteCommandHandler;
import pt.isep.sidis.airports.cqrs.commands.UpdateFlightRouteCommand;
import pt.isep.sidis.airports.cqrs.queries.FlightRouteQueryService;
import pt.isep.sidis.airports.flightroutes.api.dto.AlternativeRouteResponseDTO;
import pt.isep.sidis.airports.flightroutes.api.dto.CreateFlightRouteDTO;
import pt.isep.sidis.airports.flightroutes.api.dto.FlightRouteResponseDTO;
import pt.isep.sidis.airports.flightroutes.api.dto.NetworkDistanceResponseDTO;
import pt.isep.sidis.airports.flightroutes.api.dto.UpdateFlightRouteDTO;
import pt.isep.sidis.airports.flightroutes.domain.RouteStatus;

import java.util.List;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Tag(name = "Flight Routes", description = "Endpoints for managing flight routes (WP#3A & WP#3B)")
@RestController
@RequestMapping("/api/flight-routes")
public class FlightRouteController {

    private final FlightRouteQueryService flightRouteQueryService;
    private final FlightRouteCommandHandler flightRouteCommandHandler;

    public FlightRouteController(FlightRouteQueryService flightRouteQueryService,
                                 FlightRouteCommandHandler flightRouteCommandHandler) {
        this.flightRouteQueryService = flightRouteQueryService;
        this.flightRouteCommandHandler = flightRouteCommandHandler;
    }

    @Operation(summary = "Create a flight route",
               description = "Creates a new flight route between two OPERATIONAL airports. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "201", description = "Flight route created successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid input data, non-operational airport, or same origin and destination"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required"),
        @ApiResponse(responseCode = "404", description = "Origin or destination airport not found")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER')")
    @PostMapping
    public ResponseEntity<FlightRouteResponseDTO> createRoute(@Valid @RequestBody CreateFlightRouteDTO dto) {
        FlightRouteResponseDTO response = flightRouteCommandHandler.handle(new CreateFlightRouteCommand(dto));
        return new ResponseEntity<>(response, HttpStatus.CREATED);
    }

    @Operation(summary = "Get history of a flight route",
               description = "Returns the full change history of a flight route. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "History returned successfully"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required"),
        @ApiResponse(responseCode = "404", description = "Flight route not found")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER', 'AUDITOR')")
    @GetMapping("/{id}/history")
    public ResponseEntity<List<FlightRouteResponseDTO.RouteHistoryDTO>> getRouteHistory(
            @PathVariable("id") String routeId) {
        return ResponseEntity.ok(flightRouteQueryService.getRouteHistory(routeId));
    }

    @Operation(summary = "Deactivate a flight route",
               description = "Permanently deactivates an active flight route. Requires ATCC or BACKOFFICE_OPERATOR role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Route deactivated successfully"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC or BACKOFFICE_OPERATOR required"),
        @ApiResponse(responseCode = "404", description = "Flight route not found"),
        @ApiResponse(responseCode = "409", description = "Route is already deactivated")
    })
    @PreAuthorize("hasAnyRole('BACKOFFICE_OPERATOR', 'ATCC', 'ADMIN', 'FLIGHT_PLANNER')")
    @PatchMapping("/{id}/deactivate")
    public ResponseEntity<FlightRouteResponseDTO> deactivateRoute(@PathVariable("id") String routeId) {
        FlightRouteResponseDTO response = flightRouteCommandHandler.handle(
                new DeactivateFlightRouteCommand(routeId, "Deactivated by operator")
        );
        return ResponseEntity.ok(response);
    }

    @Operation(summary = "Update a flight route",
               description = "Updates the details of an active flight route. Requires ATCC or BACKOFFICE_OPERATOR role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Route updated successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid input data"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC or BACKOFFICE_OPERATOR required"),
        @ApiResponse(responseCode = "404", description = "Flight route not found"),
        @ApiResponse(responseCode = "409", description = "Concurrency conflict (stale version) or route is deactivated")
    })
    @PreAuthorize("hasAnyRole('BACKOFFICE_OPERATOR', 'ATCC', 'ADMIN', 'FLIGHT_PLANNER')")
    @PutMapping("/{id}")
    public ResponseEntity<FlightRouteResponseDTO> updateRoute(
            @PathVariable("id") String routeId,
            @Valid @RequestBody UpdateFlightRouteDTO dto) {
        FlightRouteResponseDTO updated = flightRouteCommandHandler.handle(new UpdateFlightRouteCommand(routeId, dto));
        return ResponseEntity.ok(updated);
    }

    @Operation(summary = "Get a flight route by ID",
               description = "Returns the full details (including history) of a specific flight route. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Route found and returned"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required"),
        @ApiResponse(responseCode = "404", description = "Flight route not found")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER', 'AUDITOR')")
    @GetMapping("/{id}")
    public ResponseEntity<FlightRouteResponseDTO> getRouteById(@PathVariable("id") String routeId) {
        return ResponseEntity.ok(flightRouteQueryService.getRouteById(routeId));
    }

    @Operation(summary = "Search and list flight routes (US114 & US214)",
               description = "Returns a paginated, HATEOAS-enriched list of routes. " +
                             "Can filter by originIata, destinationIata, status (e.g. ACTIVE), " +
                             "and sort by 'popularity' or 'distance'. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Paginated list of routes returned"),
        @ApiResponse(responseCode = "400", description = "Invalid sort parameter provided"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER', 'AUDITOR')")
    @GetMapping
    public ResponseEntity<PagedModel<EntityModel<FlightRouteResponseDTO>>> searchRoutes(
            @RequestParam(required = false) String originIata,
            @RequestParam(required = false) String destinationIata,
            @RequestParam(required = false) RouteStatus status,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            PagedResourcesAssembler<FlightRouteResponseDTO> pagedAssembler) {

        Pageable pageable = PageRequest.of(page, size);
        Page<FlightRouteResponseDTO> responsePage;

        if (sortBy != null) {
            RouteStatus filterStatus = status != null ? status : RouteStatus.ACTIVE;
            responsePage = flightRouteQueryService.getActiveRoutesSorted(filterStatus, sortBy, pageable);
        } else {
            responsePage = flightRouteQueryService.searchRoutes(originIata, destinationIata, pageable);
        }

        return ResponseEntity.ok(pagedAssembler.toModel(responsePage));
    }

    @Operation(summary = "US215: Calculate total network distance",
               description = "Calculates the total distance covered by all ACTIVE flight routes in the network. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Total distance calculated successfully"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER', 'AUDITOR')")
    @GetMapping("/network/total-distance")
    public ResponseEntity<NetworkDistanceResponseDTO> getTotalNetworkDistance() {

        Double totalDistance = flightRouteQueryService.getTotalNetworkDistance();
        NetworkDistanceResponseDTO response = new NetworkDistanceResponseDTO(totalDistance);

        response.add(linkTo(methodOn(FlightRouteController.class).getTotalNetworkDistance()).withSelfRel());
        response.add(linkTo(FlightRouteController.class).withRel("all_routes"));

        return ResponseEntity.ok(response);
    }

    @Operation(summary = "US216: Search for alternative routes",
               description = "Finds alternative combinations of active flight routes connecting two airports via layovers. Defaults to fewest-stops algorithm. Requires ATCC role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "List of alternative routes returned successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid algorithm or same origin and destination"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — ATCC required"),
        @ApiResponse(responseCode = "404", description = "Origin or destination airport not found")
    })
    @PreAuthorize("hasAnyRole('ATCC', 'ADMIN', 'FLIGHT_PLANNER', 'AUDITOR')")
    @GetMapping("/alternatives")
    public ResponseEntity<List<AlternativeRouteResponseDTO>> getAlternativeRoutes(
            @RequestParam String originIata,
            @RequestParam String destinationIata,
            @RequestParam(defaultValue = "fewest-stops") String algorithm) {

        if (originIata.equalsIgnoreCase(destinationIata)) {
            throw new IllegalArgumentException("Origin and destination must be different.");
        }

        List<AlternativeRouteResponseDTO> alternatives = flightRouteQueryService.findAlternativeRoutes(originIata, destinationIata, algorithm);

        alternatives.forEach(alt -> alt.add(
                linkTo(methodOn(FlightRouteController.class).getAlternativeRoutes(originIata, destinationIata, algorithm)).withSelfRel()
        ));

        return ResponseEntity.ok(alternatives);
    }

    @Operation(summary = "Bonus US228: Export route network data",
            description = "Exports all active routes in GeoJSON or KML format. Requires BACKOFFICE_OPERATOR role.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Export returned successfully"),
        @ApiResponse(responseCode = "400", description = "Invalid format — use 'geojson' or 'kml'"),
        @ApiResponse(responseCode = "401", description = "Missing or invalid JWT token"),
        @ApiResponse(responseCode = "403", description = "Insufficient role — BACKOFFICE_OPERATOR required")
    })
    @PreAuthorize("hasAnyRole('BACKOFFICE_OPERATOR', 'ADMIN', 'AUDITOR')")
    @GetMapping("/export")
    public ResponseEntity<String> exportRouteNetwork(@RequestParam String format) {
        return switch (format.toLowerCase()) {
            case "geojson" -> ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.parseMediaType("application/geo+json"))
                    .body(flightRouteQueryService.exportGeoJson());
            case "kml" -> ResponseEntity.ok()
                    .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.google-earth.kml+xml"))
                    .body(flightRouteQueryService.exportKml());
            default -> ResponseEntity.badRequest().body("Invalid format. Use 'geojson' or 'kml'.");
        };
    }
}
