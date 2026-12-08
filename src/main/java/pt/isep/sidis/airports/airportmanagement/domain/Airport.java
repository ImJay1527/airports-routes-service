package pt.isep.sidis.airports.airportmanagement.domain;

import jakarta.persistence.*;
import lombok.Getter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Getter
@Entity
public class Airport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @Embedded
    private Location location;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "airport_runways",
            joinColumns = @JoinColumn(name = "airport_id")
    )
    private List<Runway> runways = new ArrayList<>();

    @Embedded
    @Column(unique = true, nullable = false)
    private IATACode iataCode;

    @Embedded
    private Timezone timezone;

    @Enumerated(EnumType.STRING)
    private Status status;

    @Column(name = "last_status_change_at")
    private java.time.Instant lastStatusChangeAt;

    @ElementCollection(fetch = FetchType.EAGER)
    private List<AirplaneCertification> certifications = new ArrayList<>();

    // A3 (T2): aircraft categories this airport is certified for (e.g. CAT_C, CAT_E), matching
    // AircraftModel.certificationCategory in aircraft-maintenance-service.
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "airport_certification_categories",
            joinColumns = @JoinColumn(name = "airport_id")
    )
    @Column(name = "category")
    private Set<String> certificationCategories = new HashSet<>();

    // A3 (T2): how many departures this airport accepts per hour. Nullable so that
    // ddl-auto=update can add the column to existing rows; null means the default.
    @Column(name = "departure_slots_per_hour")
    private Integer departureSlotsPerHour;

    private String name;
    
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "airport_photos",
            joinColumns = @JoinColumn(name = "airport_id")
    )
    private List<String> photos = new ArrayList<>();

    @Embedded
    private OperationalHours operationalHours;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "airport_contacts",
            joinColumns = @JoinColumn(name = "airport_id")
    )
    private List<Contact> contacts = new ArrayList<>();

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JoinColumn(name = "airport_id")
    private List<Terminal> terminals = new ArrayList<>();

    protected Airport() {}

    public Airport(IATACode code, String name, Location location, Timezone timezone){
        if(code == null || name == null || location == null ||  timezone == null){
            throw new IllegalArgumentException("IATA Code, name and location cannot be null.");
        }
        this.iataCode = code;
        this.name = name;
        this.location = location;
        this.timezone = timezone;
        this.status = Status.OPERATIONAL;
    }

    public void updateDetails(OperationalHours operationalHours, List<Contact> contacts) {
        if (operationalHours != null) {
            this.operationalHours = operationalHours;
        }
        if (contacts != null) {
            this.contacts = new ArrayList<>(contacts);
        }
    }

    public void addRunway(Runway runway){
        if(runway == null){
            throw new IllegalArgumentException("Runway cannot be null.");
        }
        this.runways.add(runway);
    }

    public void addTerminal(Terminal terminal){
        if(terminal == null){
            throw new IllegalArgumentException("Terminal cannot be null.");
        }
        this.terminals.add(terminal);
    }
    
    public void addPhoto(String photoUrl){
        if(photoUrl == null || photoUrl.trim().isEmpty()){
             throw new IllegalArgumentException("Photo URL cannot be empty.");
        }
        this.photos.add(photoUrl);
    }

    public void changeStatus(Status newStatus) {
        changeStatus(newStatus, java.time.Instant.now());
    }

    public void changeStatus(Status newStatus, java.time.Instant timestamp) {
        if (newStatus == null) {
            throw new IllegalArgumentException("The new state cannot be null.");
        }
        if (this.status == newStatus) {
            throw new IllegalArgumentException("The airport is already in that state " + newStatus);
        }
        this.status = newStatus;
        this.lastStatusChangeAt = (timestamp != null) ? timestamp : java.time.Instant.now();
    }

    public void addCertification(String modelName) {
        boolean alreadyCertified = certifications.stream()
                .anyMatch(cert -> cert.getModelName().equals(modelName));

        if (alreadyCertified) {
            throw new IllegalArgumentException("The airport already is certified for this model: " + modelName);
        }

        this.certifications.add(new AirplaneCertification(modelName, java.time.LocalDate.now()));
    }

    public static final int DEFAULT_DEPARTURE_SLOTS_PER_HOUR = 10;

    public void addCertificationCategory(String category) {
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("Certification category cannot be empty.");
        }
        this.certificationCategories.add(category.trim().toUpperCase());
    }

    public boolean isCertifiedForCategory(String category) {
        return category != null && certificationCategories.contains(category.trim().toUpperCase());
    }

    public void setDepartureSlotsPerHour(int slotsPerHour) {
        if (slotsPerHour < 1) {
            throw new IllegalArgumentException("Departure slots per hour must be at least 1.");
        }
        this.departureSlotsPerHour = slotsPerHour;
    }

    public int getDepartureSlotsPerHour() {
        return departureSlotsPerHour != null ? departureSlotsPerHour : DEFAULT_DEPARTURE_SLOTS_PER_HOUR;
    }

    /** Length in metres of the longest runway, or 0 if the airport has no runways registered (used by rule R2). */
    public double getLongestRunwayMeters() {
        return runways.stream()
                .map(Runway::getLength)
                .filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .max()
                .orElse(0);
    }
}
