package br.com.el.branchcontrol;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/runs")
public class LocalIdeController {
    private final RunService runs;
    private final LocalIdeService ide;
    private final LocalRequest local;
    public LocalIdeController(RunService runs,LocalIdeService ide,NetworkPolicy network) {
        this.runs=runs;this.ide=ide;this.local=new LocalRequest(network);
    }
    public record OpenRequest(@NotBlank @Pattern(regexp="intellij|eclipse|vscode") String ide) {}
    @GetMapping("/{id}/ide-options") public LocalIdeService.Options options(@PathVariable String id,Authentication auth,HttpServletRequest request) {
        if(!local.allowed(request) || !ide.enabled())return LocalIdeService.Options.unavailable();
        try { return runs.ideOptions(id,AuthController.actor(auth),ide); }
        catch(AppException ex) {
            if(List.of(403,404,409).contains(ex.status()))return LocalIdeService.Options.unavailable();
            throw ex;
        }
    }
    @PostMapping("/{id}/ide") public Map<String,String> open(@PathVariable String id,@Valid @RequestBody OpenRequest body,Authentication auth,HttpServletRequest request) {
        if(!local.allowed(request))throw new AppException(403,"Abra a aplicação diretamente por localhost no próprio servidor para usar a IDE.");
        if(!ide.enabled())throw new AppException(503,"A abertura de IDE não está habilitada numa sessão interativa do servidor.");
        runs.openIde(id,AuthController.actor(auth),body.ide(),ide);
        return Map.of("message","Solicitação de abertura enviada. Confira a IDE na área de trabalho do servidor.");
    }
    static final class LocalRequest {
        private final NetworkPolicy network;
        LocalRequest(NetworkPolicy network) { this.network=network; }
        boolean allowed(HttpServletRequest request) {
            if(!network.loopback(request.getRemoteAddr()))return false;
            String host=request.getServerName();
            if(!"localhost".equalsIgnoreCase(host) && !network.loopback(host))return false;
            var headers=request.getHeaderNames();
            if(headers!=null)while(headers.hasMoreElements()) {
                String name=headers.nextElement().toLowerCase(Locale.ROOT);
                if(name.equals("forwarded") || name.startsWith("x-forwarded-"))return false;
            }
            return true;
        }
    }
}
