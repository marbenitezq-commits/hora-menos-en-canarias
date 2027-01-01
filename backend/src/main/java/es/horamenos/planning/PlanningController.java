package es.horamenos.planning;

import com.fasterxml.jackson.databind.JsonMappingException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static es.horamenos.planning.PlanningModels.*;

@RestController
@RequestMapping("/api/planning")
public class PlanningController {
    private final Planner planner;
    private final TransportCatalog catalog;

    public PlanningController(Planner planner, TransportCatalog catalog) {
        this.planner = planner;
        this.catalog = catalog;
    }

    @GetMapping("/catalog")
    public Catalog catalog() {
        return catalog.metadata();
    }

    @PostMapping("/plan")
    public PlanResult plan(@RequestBody PlanRequest request) {
        if (request.passengerConstraints() == null || request.passengerConstraints().isEmpty()) {
            throw new Planner.InvalidPlan("passengers", "Añade al menos un pasajero.");
        }
        return planner.plan(request);
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(Planner.InvalidPlan.class)
    public ApiError invalidPlan(Planner.InvalidPlan error) {
        return new ApiError("INVALID_PLAN", error.getMessage(), error.field());
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ApiError invalidBody(HttpMessageNotReadableException error) {
        String field = error.getCause() instanceof JsonMappingException cause && !cause.getPath().isEmpty()
            ? cause.getPath().getFirst().getFieldName() : null;
        String message = switch (field == null ? "" : field) {
            case "origin" -> "Selecciona la isla de inicio.";
            case "destination" -> "Selecciona la isla de fin.";
            case "startDate" -> "Introduce una fecha de inicio válida.";
            case "endDate" -> "Introduce una fecha de fin válida.";
            case "visits" -> "Revisa las islas de estancia y sus noches.";
            case "allowedModes", "preferredMode" -> "Selecciona un medio de transporte válido.";
            case "passengerConstraints" -> "Revisa los datos de los pasajeros.";
            default -> "Revisa el formato de los datos enviados.";
        };
        return new ApiError("INVALID_BODY", message, "passengerConstraints".equals(field) ? "passengers" : field);
    }

    record ApiError(String code, String message, String field) {}
}
