package net.es.nsi.pce.topology.model;

import java.util.Objects;
import net.es.nsi.pce.jaxb.topology.TypeValueType;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertThat;
import org.junit.Test;

/** labelKey must agree with labelEquals, which Partial.extend uses to count VLAN changes. */
public class LabelKeyTest {
    private static final String VLAN = "http://schemas.ogf.org/nml/2012/10/ethernet#vlan";

    @Test
    public void keysAreEqualExactlyWhenTheLabelsAre() {
        TypeValueType[] labels = {
            null, label(VLAN, "1000"), label(VLAN, "1000"), label(VLAN, "1001"), label(VLAN.toUpperCase(), "1000"),
            label(VLAN, "Abc"), label(VLAN, "aBC"), label(VLAN, null), label(VLAN, ""), label("other", "1000"),
        };
        for (TypeValueType a : labels) {
            for (TypeValueType b : labels) {
                assertThat(describe(a) + " and " + describe(b),
                        Objects.equals(NsiStpFactory.labelKey(a), NsiStpFactory.labelKey(b)),
                        is(NsiStpFactory.labelEquals(a, b)));
            }
        }
    }

    private static TypeValueType label(String type, String value) {
        TypeValueType label = new TypeValueType();
        label.setType(type);
        label.setValue(value);
        return label;
    }

    private static String describe(TypeValueType label) {
        return label == null ? "null" : label.getType() + "=" + label.getValue();
    }
}
