package es.horamenos;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaForwardController {
    @GetMapping({"/mis-viajes", "/configuracion", "/informacion"})
    public String forwardToApplication() {
        return "forward:/index.html";
    }
}
