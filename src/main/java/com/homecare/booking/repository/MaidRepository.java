package com.homecare.booking.repository;

import com.homecare.booking.model.Maid;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class MaidRepository {

    private final Map<String, Maid> maids = new ConcurrentHashMap<>();

    public Maid save(Maid maid) {
        maids.put(maid.id(), maid);
        return maid;
    }

    public Optional<Maid> findById(String id) {
        return Optional.ofNullable(maids.get(id));
    }

    public List<Maid> findAll() {
        return List.copyOf(maids.values());
    }
}
