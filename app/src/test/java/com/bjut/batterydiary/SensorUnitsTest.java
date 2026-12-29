package com.bjut.batterydiary;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.bjut.batterydiary.SensorUnits.Status.*;

public class SensorUnitsTest {
    private List<Sample> charges(int multiplier, int current, int count) {
        List<Sample> rows = new ArrayList<>();
        for (int i=0;i<count;i++) {
            for (int j=0;j<4;j++) {
                int level = 20 + i*20 + Math.min(j,2)*10;
                rows.add(new Sample(rows.size()*5*Analysis.MINUTE,level,j==3?0:1,300,4000,
                        j==3?-400:current,level*50*multiplier,rows.isEmpty(),Sample.OFF));
            }
        }
        return rows;
    }
    private Sample last(List<Sample> rows, int design) {
        return SensorUnits.resolve(rows,design).get(rows.size()-1);
    }
    @Test public void twoChargeIntegralsCanVerifyCurrentIndependentlyOfCounterScale() {
        for (int scale : new int[]{1,1000}) {
            List<Sample> rows = charges(scale,6000,2);
            Sample s = last(rows,5000);
            assertEquals(3000,s.chargeMah(),.001);
            assertEquals(scale==1?INFERRED:STANDARD,s.units.charge(s));
            assertEquals(INFERRED,s.units.current(s));
            assertEquals(1.6,s.watts(),.00001);
            assertEquals(-400,s.microamps);
            assertSame(SensorUnits.NONE,rows.get(7).units);
            Sample standard = last(charges(scale,6000000,2),5000);
            assertEquals(STANDARD,standard.units.current(standard));
            assertEquals(-.4,standard.currentMa(),.00001);
        }
    }
    @Test public void insufficientOrConflictingEvidenceAndBoundaryProtectSmallCurrents() {
        List<Sample> rows = charges(1,6000,2);
        assertTrue(Double.isNaN(last(rows,0).watts()));
        assertTrue(Double.isNaN(last(rows,1500).chargeMah()));
        assertTrue(Double.isNaN(last(rows.subList(0,4),5000).watts()));
        rows.set(4,new Sample(20*Analysis.MINUTE,40,1,300,4000,6000,2000,true));
        assertTrue(Double.isNaN(last(rows,5000).watts()));
        rows.set(4,new Sample(20*Analysis.MINUTE,40,1,300,4000,6000000,2000,false));
        rows.set(5,new Sample(25*Analysis.MINUTE,50,1,300,4000,6000000,2500,false));
        assertTrue(Double.isNaN(last(rows,5000).watts()));
        assertEquals(-.4,last(charges(1000,6000000,1),0).currentMa(),.0001);
    }
    @Test public void missingValuesAndLongGapNeverBorrowOldEvidence() {
        List<Sample> rows = charges(1,6000,2);
        rows.add(new Sample(60*Analysis.MINUTE,60,0,300,4000,-400,3000,false));
        assertEquals(UNKNOWN,last(rows,5000).units.current(last(rows,5000)));
        rows.add(new Sample(61*Analysis.MINUTE,60,0,300,4000,Sample.NA,Sample.NA,false));
        Sample s = last(rows,5000);
        assertEquals(MISSING,s.units.charge(s));
        assertEquals(MISSING,s.units.current(s));
        assertTrue(Double.isNaN(s.watts()));
    }

    @Test public void anomalousIndividualCounterKeepsRawValueEvenInsideCalibratedBlock() {
        List<Sample> rows = charges(1,6000,2);
        rows.add(new Sample(36*Analysis.MINUTE,60,0,320,4000,-500,123,false));
        Sample s = last(rows,5000);
        assertEquals(123,s.microampHours);
        assertTrue(Double.isNaN(s.chargeMah()));
        assertEquals(2,s.watts(),.00001);
    }

    @Test public void evidenceExpiresAndCurrentCannotFlipOnOneConflictingSession() {
        List<Sample> rows = charges(1,6000,3);
        List<Sample> other = charges(1,6000000,3);
        for (int i=8;i<12;i++) rows.set(i,other.get(i));
        assertTrue(Double.isNaN(last(rows,5000).watts()));
        for (int i=60;i<=1560;i+=15)
            rows.add(new Sample(i*Analysis.MINUTE,80,0,300,4000,-400,4000,false));
        Sample s = last(rows,5000);
        assertEquals(UNKNOWN,s.units.charge(s));
        assertEquals(UNKNOWN,s.units.current(s));
    }
}
