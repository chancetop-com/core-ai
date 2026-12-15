package ai.core.server.evaluation;

import ai.core.api.server.AgentRunWebService;
import ai.core.api.server.DatasetWebService;
import ai.core.api.server.evaluation.EvaluationWebService;
import ai.core.server.evaluation.service.EvalValidationException;
import ai.core.server.web.EvaluationWebServiceImpl;
import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.ResponseStatus;
import core.framework.internal.bean.BeanClassValidator;
import core.framework.internal.web.service.WebServiceInterfaceValidator;
import core.framework.internal.web.service.WebServiceImplValidator;
import core.framework.log.Severity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author stephen
 */
class EvaluationWebServiceContractTest {
    @Test
    void interfaceAndImplementationPassCoreNgValidation() {
        assertDoesNotThrow(() -> {
            var beanValidator = new BeanClassValidator();
            new WebServiceInterfaceValidator(AgentRunWebService.class, beanValidator).validate();
            new WebServiceInterfaceValidator(DatasetWebService.class, beanValidator).validate();
            new WebServiceInterfaceValidator(EvaluationWebService.class, beanValidator).validate();
            new WebServiceImplValidator<>(EvaluationWebService.class, new EvaluationWebServiceImpl()).validate();
        });
    }

    @Test
    void validationExceptionMapsToHttpBadRequest() {
        var status = EvalValidationException.class.getAnnotation(ResponseStatus.class);
        assertNotNull(status);
        assertEquals(HTTPStatus.BAD_REQUEST, status.value());

        var error = new EvalValidationException("body", "configJson must be valid JSON");
        assertEquals("BAD_REQUEST", error.errorCode());
        assertEquals(Severity.WARN, error.severity());
        assertEquals("body", error.field);
        assertEquals("configJson must be valid JSON", error.getMessage());
    }
}
